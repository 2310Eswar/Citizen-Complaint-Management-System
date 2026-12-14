package com.civic.complaints.service.complaint;

import com.civic.complaints.dto.complaint.ComplaintSubmissionResponse;
import com.civic.complaints.dto.complaint.CreateComplaintRequest;
import com.civic.complaints.entity.*;
import com.civic.complaints.exception.BusinessException;
import com.civic.complaints.exception.ResourceNotFoundException;
import com.civic.complaints.repository.*;
import com.civic.complaints.security.RateLimitService;
import com.civic.complaints.security.UserPrincipal;
import com.civic.complaints.service.admin.AdminAuditService;
import com.civic.complaints.service.admin.AdminSupport;
import com.civic.complaints.service.notification.MailEvents;
import com.civic.complaints.service.notification.MailTemplate;
import com.civic.complaints.service.sla.SlaService;
import com.civic.complaints.service.storage.ImageProcessingService;
import com.civic.complaints.service.storage.ImageProcessingService.ProcessedImage;
import com.civic.complaints.service.storage.StorageService;
import com.civic.complaints.service.storage.StorageService.StoredFilePair;
import com.civic.complaints.service.workflow.WorkflowEvents;
import com.civic.complaints.service.workflow.WorkflowNotificationService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.PrecisionModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
@RequiredArgsConstructor
@Slf4j
public class ComplaintSubmissionService {

    private static final GeometryFactory GEOMETRY_FACTORY = new GeometryFactory(new PrecisionModel(), 4326);

    private final ComplaintRepository complaintRepository;
    private final ComplaintAttachmentRepository attachmentRepository;
    private final ComplaintIdempotencyKeyRepository idempotencyKeyRepository;
    private final CategoryRepository categoryRepository;
    private final DepartmentRepository departmentRepository;
    private final WardRepository wardRepository;
    private final UserRepository userRepository;
    private final NotificationRepository notificationRepository;
    private final TicketCounterService ticketCounterService;
    private final SlaService slaService;
    private final HistoryService historyService;
    private final TextSanitizerService textSanitizerService;
    private final GeoValidationService geoValidationService;
    private final ImageProcessingService imageProcessingService;
    private final StorageService storageService;
    private final RateLimitService rateLimitService;
    private final AdminAuditService auditService;
    private final AdminSupport adminSupport;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Value("${app.complaints.duplicate-radius-meters:50.0}")
    private double duplicateRadiusMeters;

    @Value("${app.complaints.rate-limit-per-hour:3}")
    private int citizenHourlyLimit;

    @Value("${app.complaints.rate-limit-per-day:10}")
    private int citizenDailyLimit;

    @Value("${app.complaints.rate-limit-ip-per-hour:20}")
    private int ipHourlyLimit;

    @Value("${app.storage.max-files:3}")
    private int maxFiles;

    @Value("${app.storage.max-total-bytes:15728640}")
    private long maxTotalBytes;

    @Transactional
    public ComplaintSubmissionResponse submitComplaint(
            CreateComplaintRequest request,
            List<MultipartFile> files,
            String idempotencyKeyHeader,
            UserPrincipal principal) {

        Instant now = clock.instant();
        UUID citizenId = principal.getId();
        UUID parsedIdempotencyKey = parseIdempotencyKey(idempotencyKeyHeader);

        // 1. Check 24h idempotency replay before consuming rate limits or storage
        if (parsedIdempotencyKey != null) {
            complaintRepository.acquireAdvisoryXactLock("idem:" + citizenId + ":" + parsedIdempotencyKey);
            Optional<ComplaintIdempotencyKey> existingOpt =
                    idempotencyKeyRepository.findByCitizenIdAndIdempotencyKey(citizenId, parsedIdempotencyKey);
            if (existingOpt.isPresent()) {
                ComplaintIdempotencyKey existing = existingOpt.get();
                if (existing.getExpiresAt().isAfter(now)) {
                    ComplaintSubmissionResponse cached =
                            objectMapper.convertValue(existing.getResponsePayload(), ComplaintSubmissionResponse.class);
                    cached.setServerTime(now);
                    return cached;
                }
                idempotencyKeyRepository.delete(existing);
                idempotencyKeyRepository.flush();
            }
        }

        // 2. Enforce citizen suspension/posting-restriction before rate limits or DB writes
        User citizen = userRepository.findById(citizenId)
                .orElseThrow(() -> new ResourceNotFoundException("Citizen account not found"));
        if (!citizen.isActive() || citizen.getAnonymizedAt() != null) {
            throw new AccessDeniedException("Your account is suspended and cannot submit complaints.");
        }
        if (citizen.isPostingRestricted()) {
            String reasonSuffix = (citizen.getRestrictionReason() != null && !citizen.getRestrictionReason().isBlank())
                    ? " Reason: " + citizen.getRestrictionReason()
                    : "";
            throw new AccessDeniedException("Your account is restricted from posting new complaints." + reasonSuffix);
        }

        // 3. Enforce citizen hourly/daily and IP hourly rate limits
        enforceSubmissionRateLimits(citizenId);

        // 4. Validate domain inputs, coordinates, text normalization, and images

        Category category = categoryRepository.findById(request.getCategoryId())
                .orElseThrow(() -> new ResourceNotFoundException("Complaint category not found"));
        if (!category.isActive()) {
            throw new BusinessException("Selected complaint category is inactive.");
        }

        Department department = departmentRepository.findById(category.getDepartmentId())
                .orElseThrow(() -> new ResourceNotFoundException("Category department not found"));
        if (!department.isActive()) {
            throw new BusinessException("Department for the selected category is currently inactive.");
        }

        geoValidationService.validateCoordinates(request.getLatitude(), request.getLongitude());
        geoValidationService.validateAccuracy(request.getAccuracyMeters());

        String normalizedDescription = textSanitizerService.sanitizeAndValidateDescription(request.getDescription());
        String normalizedAddress = resolveAddressText(request.getAddress(), request.getLatitude(), request.getLongitude());
        AddressSource addressSource = request.getAddressSource() != null ? request.getAddressSource() : AddressSource.MANUAL;

        List<MultipartFile> safeFiles = (files == null) ? List.of() : files;
        validateMultipartList(safeFiles);
        List<ProcessedImage> processedImages = processUploadedImages(safeFiles, request.getLatitude(), request.getLongitude());
        Boolean overallPhotoMatches = summarizePhotoLocationMatch(processedImages);

        // 4. Detect active municipal ward (lowest ward_number on tie), falling back to protected Ward 99
        Optional<Ward> matchedWard = wardRepository.findActiveWardByPoint(request.getLongitude(), request.getLatitude());
        boolean wardFallback = matchedWard.isEmpty();
        Ward assignedWard = matchedWard.orElseGet(() -> wardRepository.findFirstByIsProtectedTrue()
                .or(() -> wardRepository.findByWardNumber(99))
                .orElseThrow(() -> new IllegalStateException("System Ward 99 (Unassigned) is missing")));

        // 5. Critical duplicate-check-and-insert section under per-category advisory lock
        // Coarse lock trade-off: serializes concurrent submissions per category cleanly without blocking other categories.
        complaintRepository.acquireAdvisoryXactLock("dup:" + category.getId());

        Optional<UUID> duplicateParentIdOpt = complaintRepository.findNearestOpenDuplicateRoot(
                category.getId(),
                request.getLongitude(),
                request.getLatitude(),
                duplicateRadiusMeters
        );

        ComplaintSubmissionResponse response;
        UUID recordedComplaintId;

        if (duplicateParentIdOpt.isPresent()) {
            Complaint parent = complaintRepository.findById(duplicateParentIdOpt.get())
                    .orElseThrow(() -> new IllegalStateException("Matched parent complaint disappeared"));

            // Same citizen reporting the same parent twice does not increment affected_count or create another row
            Optional<Complaint> existingSameCitizenLink = findExistingSameCitizenLink(parent, citizenId);
            if (existingSameCitizenLink.isPresent()) {
                Complaint linked = existingSameCitizenLink.get();
                Department linkedDept = departmentRepository.findById(linked.getDepartmentId()).orElse(department);
                Ward linkedWard = (linked.getWardId() != null)
                        ? wardRepository.findById(linked.getWardId()).orElse(assignedWard)
                        : assignedWard;
                response = ComplaintSubmissionResponse.builder()
                        .id(linked.getId())
                        .ticketNo(linked.getTicketNo())
                        .status(parent.getStatus())
                        .merged(true)
                        .parentTicketNo(parent.getTicketNo())
                        .wardName(linkedWard.getName())
                        .departmentName(linkedDept.getName())
                        .address(linked.getAddressText())
                        .affectedCount(parent.getAffectedCount())
                        .slaDueAt(parent.getSlaDueAt())
                        .createdAt(linked.getCreatedAt())
                        .serverTime(now)
                        .build();
                recordedComplaintId = linked.getId();
                saveIdempotencyRecord(parsedIdempotencyKey, citizenId, recordedComplaintId, response, now);
                return response;
            }

            List<StoredFilePair> storedFiles = storeFilesWithRollbackCleanup(processedImages);
            SlaService.SlaWindow slaWindow = slaService.calculateInitialWindow(
                    category.getId(), category.getDefaultPriority(), now);

            // Allocate ticket counter as late as possible to minimize row lock duration
            String ticketNo = ticketCounterService.nextTicketNumber();
            Point point = createPoint(request.getLongitude(), request.getLatitude());

            Complaint child = Complaint.builder()
                    .ticketNo(ticketNo)
                    .citizenId(citizenId)
                    .parentComplaintId(parent.getId())
                    .categoryId(category.getId())
                    .departmentId(department.getId())
                    .wardId(assignedWard.getId())
                    .priority(category.getDefaultPriority())
                    .status(ComplaintStatus.SUBMITTED)
                    .escalationLevel(0)
                    .location(point)
                    .accuracyM(request.getAccuracyMeters())
                    .addressText(normalizedAddress)
                    .addressSource(addressSource)
                    .description(normalizedDescription)
                    .isAnonymous(request.isAnonymous())
                    .affectedCount(1)
                    .slaWindowSeconds(slaWindow.windowSeconds())
                    .slaDueAt(slaWindow.dueAt())
                    .photoLocationMatches(overallPhotoMatches)
                    .createdAt(now)
                    .updatedAt(now)
                    .build();

            Complaint savedChild = complaintRepository.saveAndFlush(child);
            complaintRepository.incrementAffectedCount(parent.getId(), now);
            int updatedAffectedCount = parent.getAffectedCount() + 1;

            persistAttachmentEntities(savedChild.getId(), processedImages, storedFiles, now);
            historyService.recordInitialSubmission(
                    savedChild, citizenId, "Merged with existing complaint " + parent.getTicketNo());
            recordWardFallbackAuditIfNeeded(wardFallback, savedChild.getId(), ticketNo);

            ComplaintStatus citizenParentStatus = WorkflowNotificationService.projectCitizenStatus(parent.getStatus());
            publishCitizenNotification(citizen, savedChild.getId(), MailTemplate.DUPLICATE_MERGED,
                    parent.getTicketNo(), citizenParentStatus, now);

            response = ComplaintSubmissionResponse.builder()
                    .id(savedChild.getId())
                    .ticketNo(savedChild.getTicketNo())
                    .status(citizenParentStatus)
                    .merged(true)
                    .parentTicketNo(parent.getTicketNo())
                    .wardName(assignedWard.getName())
                    .departmentName(department.getName())
                    .address(savedChild.getAddressText())
                    .affectedCount(updatedAffectedCount)
                    .slaDueAt(parent.getSlaDueAt())
                    .createdAt(savedChild.getCreatedAt())
                    .serverTime(now)
                    .build();
            recordedComplaintId = savedChild.getId();
        } else {
            List<StoredFilePair> storedFiles = storeFilesWithRollbackCleanup(processedImages);
            SlaService.SlaWindow slaWindow = slaService.calculateInitialWindow(
                    category.getId(), category.getDefaultPriority(), now);

            // Allocate ticket counter as late as possible to minimize row lock duration
            String ticketNo = ticketCounterService.nextTicketNumber();
            Point point = createPoint(request.getLongitude(), request.getLatitude());

            Complaint root = Complaint.builder()
                    .ticketNo(ticketNo)
                    .citizenId(citizenId)
                    .parentComplaintId(null)
                    .categoryId(category.getId())
                    .departmentId(department.getId())
                    .wardId(assignedWard.getId())
                    .priority(category.getDefaultPriority())
                    .status(ComplaintStatus.SUBMITTED)
                    .escalationLevel(0)
                    .location(point)
                    .accuracyM(request.getAccuracyMeters())
                    .addressText(normalizedAddress)
                    .addressSource(addressSource)
                    .description(normalizedDescription)
                    .isAnonymous(request.isAnonymous())
                    .affectedCount(1)
                    .slaWindowSeconds(slaWindow.windowSeconds())
                    .slaDueAt(slaWindow.dueAt())
                    .photoLocationMatches(overallPhotoMatches)
                    .createdAt(now)
                    .updatedAt(now)
                    .build();

            Complaint savedRoot = complaintRepository.saveAndFlush(root);
            persistAttachmentEntities(savedRoot.getId(), processedImages, storedFiles, now);
            historyService.recordInitialSubmission(savedRoot, citizenId, "Complaint submitted");
            recordWardFallbackAuditIfNeeded(wardFallback, savedRoot.getId(), ticketNo);

            publishCitizenNotification(citizen, savedRoot.getId(), MailTemplate.COMPLAINT_RECEIVED,
                    savedRoot.getTicketNo(), ComplaintStatus.SUBMITTED, now);
            eventPublisher.publishEvent(new WorkflowEvents.ComplaintSubmittedEvent(savedRoot.getId()));

            response = ComplaintSubmissionResponse.builder()
                    .id(savedRoot.getId())
                    .ticketNo(savedRoot.getTicketNo())
                    .status(savedRoot.getStatus())
                    .merged(false)
                    .parentTicketNo(null)
                    .wardName(assignedWard.getName())
                    .departmentName(department.getName())
                    .address(savedRoot.getAddressText())
                    .affectedCount(savedRoot.getAffectedCount())
                    .slaDueAt(savedRoot.getSlaDueAt())
                    .createdAt(savedRoot.getCreatedAt())
                    .serverTime(now)
                    .build();
            recordedComplaintId = savedRoot.getId();
        }

        saveIdempotencyRecord(parsedIdempotencyKey, citizenId, recordedComplaintId, response, now);
        return response;
    }

    private UUID parseIdempotencyKey(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            throw new BusinessException("Idempotency-Key header must be a valid UUID.");
        }
    }

    private void enforceSubmissionRateLimits(UUID citizenId) {
        String ip = adminSupport.resolveClientIp();
        rateLimitService.checkWindowLimit(
                "complaint:submit:citizen:1h:" + citizenId,
                citizenHourlyLimit,
                Duration.ofHours(1),
                "Hourly complaint submission limit reached. Please try again later.");
        rateLimitService.checkWindowLimit(
                "complaint:submit:citizen:24h:" + citizenId,
                citizenDailyLimit,
                Duration.ofDays(1),
                "Daily complaint submission limit reached. Please try again tomorrow.");
        rateLimitService.checkWindowLimit(
                "complaint:submit:ip:1h:" + ip,
                ipHourlyLimit,
                Duration.ofHours(1),
                "Too many complaint submissions from this network. Please try again later.");
    }

    private String resolveAddressText(String rawAddress, double lat, double lng) {
        String cleaned = textSanitizerService.sanitizePlainText(rawAddress);
        if (cleaned.isBlank()) {
            return String.format(Locale.ROOT, "Pinned coordinates: %.5f, %.5f", lat, lng);
        }
        return cleaned.substring(0, Math.min(cleaned.length(), 500));
    }

    private void validateMultipartList(List<MultipartFile> files) {
        if (files.size() > maxFiles) {
            throw new BusinessException("A maximum of " + maxFiles + " image files may be attached per complaint.");
        }
        long totalSize = 0L;
        for (MultipartFile f : files) {
            if (f != null) {
                totalSize += Math.max(0L, f.getSize());
            }
        }
        if (totalSize > maxTotalBytes) {
            throw new com.civic.complaints.exception.PayloadTooLargeException(
                    "Total uploaded photo size exceeds the allowed limit.");
        }
    }

    private List<ProcessedImage> processUploadedImages(List<MultipartFile> files, double lat, double lng) {
        List<ProcessedImage> list = new ArrayList<>();
        for (MultipartFile file : files) {
            list.add(imageProcessingService.process(file, lat, lng));
        }
        return list;
    }

    private Boolean summarizePhotoLocationMatch(List<ProcessedImage> images) {
        boolean anyMatch = false;
        boolean anyEvaluated = false;
        for (ProcessedImage img : images) {
            if (img.photoLocationMatches() != null) {
                anyEvaluated = true;
                if (Boolean.TRUE.equals(img.photoLocationMatches())) {
                    anyMatch = true;
                }
            }
        }
        if (!anyEvaluated) {
            return null;
        }
        return anyMatch;
    }

    private Optional<Complaint> findExistingSameCitizenLink(Complaint parent, UUID citizenId) {
        if (parent.getCitizenId().equals(citizenId)) {
            return Optional.of(parent);
        }
        return complaintRepository.findByParentComplaintIdAndCitizenId(parent.getId(), citizenId);
    }

    private List<StoredFilePair> storeFilesWithRollbackCleanup(List<ProcessedImage> processedImages) {
        List<StoredFilePair> storedPairs = new ArrayList<>();
        for (ProcessedImage img : processedImages) {
            storedPairs.add(storageService.storeComplaintPhoto(
                    img.fullBytes(),
                    img.format().extension(),
                    img.thumbnailBytes()));
        }

        if (!storedPairs.isEmpty() && TransactionSynchronizationManager.isSynchronizationActive()) {
            final List<StoredFilePair> toCleanup = List.copyOf(storedPairs);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status != TransactionSynchronization.STATUS_COMMITTED) {
                        for (StoredFilePair pair : toCleanup) {
                            storageService.deleteQuietly(pair.storedFilename());
                            storageService.deleteQuietly(pair.thumbnailFilename());
                        }
                    }
                }
            });
        }
        return storedPairs;
    }

    private void persistAttachmentEntities(UUID complaintId,
                                           List<ProcessedImage> processedImages,
                                           List<StoredFilePair> storedFiles,
                                           Instant now) {
        for (int i = 0; i < processedImages.size(); i++) {
            ProcessedImage img = processedImages.get(i);
            StoredFilePair pair = storedFiles.get(i);
            ComplaintAttachment entity = ComplaintAttachment.builder()
                    .complaintId(complaintId)
                    .storedFilename(pair.storedFilename())
                    .thumbnailFilename(pair.thumbnailFilename())
                    .originalFilename(img.sanitizedOriginalFilename())
                    .mimeType(img.format().mimeType())
                    .fileSize((long) img.fullBytes().length)
                    .attachmentType(AttachmentType.BEFORE)
                    .sha256(img.sha256())
                    .width(img.width())
                    .height(img.height())
                    .magicVerified(true)
                    .citizenVisible(true)
                    .photoLocationMatches(img.photoLocationMatches())
                    .uploadedAt(now)
                    .build();
            attachmentRepository.save(entity);
        }
    }

    private void recordWardFallbackAuditIfNeeded(boolean wardFallback, UUID complaintId, String ticketNo) {
        if (!wardFallback) {
            return;
        }
        // Intentionally omit coordinates from audit metadata to prevent logging location alongside user IDs.
        auditService.record(
                "UNASSIGNED_WARD_FALLBACK",
                "COMPLAINT",
                complaintId,
                null,
                Map.of("ticketNo", ticketNo, "wardNumber", 99)
        );
    }

    private void publishCitizenNotification(User citizen,
                                            UUID complaintId,
                                            MailTemplate template,
                                            String ticketNo,
                                            ComplaintStatus effectiveStatus,
                                            Instant now) {
        ComplaintStatus citizenStatus = WorkflowNotificationService.projectCitizenStatus(effectiveStatus);
        String title = (template == MailTemplate.DUPLICATE_MERGED)
                ? "Report linked to " + ticketNo
                : "Complaint received: " + ticketNo;
        String message = (template == MailTemplate.DUPLICATE_MERGED)
                ? "Your report was linked to active ticket " + ticketNo + " (" + citizenStatus.name() + ")."
                : "Complaint " + ticketNo + " registered with status " + citizenStatus.name() + ".";

        notificationRepository.save(Notification.builder()
                .userId(citizen.getId())
                .complaintId(complaintId)
                .title(title)
                .message(message)
                .channel(NotificationChannelType.IN_APP)
                .status(NotificationStatus.PENDING)
                .templateName(template.getCode())
                .isRead(false)
                .sentAt(now)
                .build());

        eventPublisher.publishEvent(new MailEvents.NotificationEmailEvent(
                citizen.getId(),
                complaintId,
                citizen.getEmail(),
                citizen.getPreferredLanguage(),
                template,
                Map.of(
                        "ticketNo", ticketNo,
                        "status", citizenStatus.name(),
                        "recipientName", citizen.getFullName()
                )
        ));
    }

    private void saveIdempotencyRecord(UUID key,
                                       UUID citizenId,
                                       UUID complaintId,
                                       ComplaintSubmissionResponse response,
                                       Instant now) {
        if (key == null) {
            return;
        }
        Map<String, Object> payloadMap = objectMapper.convertValue(response, new TypeReference<>() {});
        ComplaintIdempotencyKey record = ComplaintIdempotencyKey.builder()
                .citizenId(citizenId)
                .idempotencyKey(key)
                .complaintId(complaintId)
                .responseStatus(201)
                .responsePayload(payloadMap)
                .createdAt(now)
                .expiresAt(now.plus(24, ChronoUnit.HOURS))
                .build();
        idempotencyKeyRepository.save(record);
    }

    private Point createPoint(double lng, double lat) {
        Point p = GEOMETRY_FACTORY.createPoint(new Coordinate(lng, lat));
        p.setSRID(4326);
        return p;
    }
}
