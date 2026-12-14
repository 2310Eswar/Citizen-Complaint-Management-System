package com.civic.complaints.service.workflow;

import com.civic.complaints.dto.admin.PageResponse;
import com.civic.complaints.dto.complaint.CommentDtos.CommentDto;
import com.civic.complaints.dto.complaint.ComplaintDetailDto.AttachmentMetadataDto;
import com.civic.complaints.dto.complaint.ComplaintDetailDto.ComplaintTimelineItemDto;
import com.civic.complaints.dto.officer.OfficerWorkflowDtos.*;
import com.civic.complaints.entity.*;
import com.civic.complaints.exception.BusinessException;
import com.civic.complaints.exception.InvalidStateTransitionException;
import com.civic.complaints.exception.PayloadTooLargeException;
import com.civic.complaints.exception.ResourceNotFoundException;
import com.civic.complaints.exception.UnprocessableEntityException;
import com.civic.complaints.repository.*;
import com.civic.complaints.security.AccessPolicy;
import com.civic.complaints.security.UserPrincipal;
import com.civic.complaints.service.admin.AdminAuditService;
import com.civic.complaints.service.complaint.HistoryService;
import com.civic.complaints.service.complaint.TextSanitizerService;
import com.civic.complaints.service.notification.MailTemplate;
import com.civic.complaints.service.sla.SlaService;
import com.civic.complaints.service.storage.ImageProcessingService;
import com.civic.complaints.service.storage.ImageProcessingService.ProcessedImage;
import com.civic.complaints.service.storage.StorageService;
import com.civic.complaints.service.storage.StorageService.StoredFilePair;
import com.civic.complaints.service.workflow.ComplaintStateMachine.ActorContext;
import com.civic.complaints.service.workflow.ComplaintStateMachine.ComplaintEvent;
import com.civic.complaints.service.workflow.ComplaintStateMachine.TransitionCommand;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.util.HtmlUtils;

import java.time.Clock;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class OfficerWorkflowService {

    private static final Set<String> ALLOWED_SORT_FIELDS = Set.of(
            "slaDueAt", "createdAt", "updatedAt", "priority", "status", "escalationLevel", "affectedCount", "ticketNo"
    );

    private final ComplaintRepository complaintRepository;
    private final ComplaintAttachmentRepository attachmentRepository;
    private final ComplaintHistoryRepository historyRepository;
    private final ComplaintCommentRepository commentRepository;
    private final OfficerRepository officerRepository;
    private final CategoryRepository categoryRepository;
    private final DepartmentRepository departmentRepository;
    private final WardRepository wardRepository;
    private final UserRepository userRepository;
    private final ComplaintStateMachine stateMachine;
    private final WorkflowNotificationService notificationService;
    private final AccessPolicy accessPolicy;
    private final AdminAuditService adminAuditService;
    private final HistoryService historyService;
    private final SlaService slaService;
    private final TextSanitizerService textSanitizerService;
    private final ImageProcessingService imageProcessingService;
    private final StorageService storageService;
    private final Clock clock;

    @Value("${app.pagination.max-page-size:50}")
    private int maxPageSize;

    @Value("${app.storage.max-files:3}")
    private int maxFilesPerUpload;

    @Value("${app.storage.max-total-bytes:15728640}")
    private long maxTotalBytes;

    @Transactional(readOnly = true)
    public PageResponse<OfficerQueueItemDto> listQueue(
            ComplaintStatus status,
            PriorityLevel priority,
            UUID wardId,
            UUID categoryId,
            Integer escalationLevel,
            Boolean assignedToMe,
            Boolean escalatedToMe,
            Boolean unassignedQueue,
            String ticketNo,
            int page,
            int size,
            String sortBy,
            String direction) {

        UserPrincipal viewer = requireOfficerOrAdmin();
        Officer currentOfficer = resolveOfficer(viewer);

        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(1, size), maxPageSize);
        String field = (sortBy != null && ALLOWED_SORT_FIELDS.contains(sortBy)) ? sortBy : "slaDueAt";
        Sort.Direction dir = "desc".equalsIgnoreCase(direction) ? Sort.Direction.DESC : Sort.Direction.ASC;
        Pageable pageable = PageRequest.of(safePage, safeSize, Sort.by(dir, field));

        Specification<Complaint> spec = buildScopedSpecification(
                viewer, currentOfficer, status, priority, wardId, categoryId,
                escalationLevel, assignedToMe, escalatedToMe, unassignedQueue, ticketNo
        );

        Page<Complaint> results = complaintRepository.findAll(spec, pageable);
        List<Complaint> rows = results.getContent();
        if (rows.isEmpty()) {
            return PageResponse.from(results.map(c -> null));
        }

        Map<UUID, Category> categories = categoryRepository.findAllById(
                rows.stream().map(Complaint::getCategoryId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(Category::getId, Function.identity()));
        Map<UUID, Department> departments = departmentRepository.findAllById(
                rows.stream().map(Complaint::getDepartmentId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(Department::getId, Function.identity()));
        Set<UUID> wardIds = rows.stream().map(Complaint::getWardId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<UUID, Ward> wards = wardIds.isEmpty() ? Map.of()
                : wardRepository.findAllById(wardIds).stream().collect(Collectors.toMap(Ward::getId, Function.identity()));

        List<UUID> ids = rows.stream().map(Complaint::getId).toList();
        List<ComplaintAttachment> pageAttachments = attachmentRepository.findByComplaintIdInOrderByUploadedAtAsc(ids);
        Map<UUID, Long> attCounts = pageAttachments.stream()
                .collect(Collectors.groupingBy(ComplaintAttachment::getComplaintId, Collectors.counting()));
        Set<UUID> hasAfterPhotoIds = pageAttachments.stream()
                .filter(a -> a.getAttachmentType() == AttachmentType.AFTER)
                .map(ComplaintAttachment::getComplaintId)
                .collect(Collectors.toSet());

        Map<UUID, Officer> officerCache = new HashMap<>();
        Set<UUID> officerIdsToLoad = new HashSet<>();
        for (Complaint c : rows) {
            if (c.getAssignedOfficerId() != null) officerIdsToLoad.add(c.getAssignedOfficerId());
            if (c.getWardHeadId() != null) officerIdsToLoad.add(c.getWardHeadId());
        }
        if (!officerIdsToLoad.isEmpty()) {
            officerRepository.findAllById(officerIdsToLoad).forEach(o -> officerCache.put(o.getId(), o));
        }

        String actorDeptName = (currentOfficer != null && currentOfficer.getDepartmentId() != null)
                ? departmentRepository.findById(currentOfficer.getDepartmentId()).map(Department::getName).orElse(null)
                : null;
        ActorContext actorContext = toActorContext(viewer, currentOfficer, actorDeptName);
        Instant serverNow = clock.instant();
        Page<OfficerQueueItemDto> mapped = results.map(c -> {
            Category cat = categories.get(c.getCategoryId());
            Department dept = departments.get(c.getDepartmentId());
            Ward ward = c.getWardId() != null ? wards.get(c.getWardId()) : null;
            Officer assignedOff = c.getAssignedOfficerId() != null ? officerCache.get(c.getAssignedOfficerId()) : null;
            Officer wardHeadOff = c.getWardHeadId() != null ? officerCache.get(c.getWardHeadId()) : null;
            int cycle = c.getSlaCycle() != null ? c.getSlaCycle() : 1;
            var actions = stateMachine.computeAllowedActions(c, c, actorContext, hasAfterPhotoIds.contains(c.getId()));
            return OfficerQueueItemDto.builder()
                    .id(c.getId())
                    .ticketNo(c.getTicketNo())
                    .categoryId(c.getCategoryId())
                    .categoryName(cat != null ? cat.getName() : null)
                    .departmentId(c.getDepartmentId())
                    .departmentName(dept != null ? dept.getName() : null)
                    .wardId(c.getWardId())
                    .wardNumber(ward != null ? ward.getWardNumber() : null)
                    .wardName(ward != null ? ward.getName() : null)
                    .priority(c.getPriority())
                    .status(c.getStatus())
                    .escalationLevel(c.getEscalationLevel())
                    .slaDueAt(c.getSlaDueAt())
                    .slaWindowSeconds(c.getSlaWindowSeconds())
                    .slaPausedAt(c.getSlaPausedAt())
                    .slaPaused(c.getSlaPausedAt() != null)
                    .slaState(slaService.evaluateSlaState(c, serverNow))
                    .slaFraction(slaService.fraction(c, serverNow))
                    .slaCycle(cycle)
                    .affectedCount(c.getAffectedCount())
                    .attachmentCount(attCounts.getOrDefault(c.getId(), 0L))
                    .assignedOfficerId(c.getAssignedOfficerId())
                    .assignedOfficerName(assignedOff != null && assignedOff.getUser() != null ? assignedOff.getUser().getFullName() : null)
                    .wardHeadId(c.getWardHeadId())
                    .wardHeadName(wardHeadOff != null && wardHeadOff.getUser() != null ? wardHeadOff.getUser().getFullName() : null)
                    .escalationHandlerId(c.getEscalationHandlerId())
                    .unassignedQueue(c.isUnassignedQueue())
                    .needsReassignment(c.isNeedsReassignment())
                    .createdAt(c.getCreatedAt())
                    .serverTime(serverNow)
                    .allowedActions(actions.getAllowedActions())
                    .blockedReasons(actions.getBlockedReasons())
                    .build();
        });
        return PageResponse.from(mapped);
    }

    @Transactional(readOnly = true)
    public OfficerComplaintDetailDto getDetail(UUID complaintId) {
        UserPrincipal viewer = requireOfficerOrAdmin();
        Officer currentOfficer = resolveOfficer(viewer);
        Complaint complaint = loadRootComplaintForOfficerRead(complaintId, viewer, currentOfficer);

        Category category = categoryRepository.findById(complaint.getCategoryId()).orElse(null);
        Department department = departmentRepository.findById(complaint.getDepartmentId()).orElse(null);
        Ward ward = complaint.getWardId() != null ? wardRepository.findById(complaint.getWardId()).orElse(null) : null;
        Officer wardHeadOfficer = complaint.getWardHeadId() != null
                ? officerRepository.findById(complaint.getWardHeadId()).orElse(null) : null;
        Officer assignedOfficer = complaint.getAssignedOfficerId() != null
                ? officerRepository.findById(complaint.getAssignedOfficerId()).orElse(null) : null;
        Officer escalationHandler = complaint.getEscalationHandlerId() != null
                ? officerRepository.findById(complaint.getEscalationHandlerId()).orElse(null) : null;

        User citizen = userRepository.findById(complaint.getCitizenId()).orElse(null);
        boolean canSeeMaskedContact = accessPolicy.canViewMaskedCitizenContact() && !complaint.isAnonymous();

        String citizenDisplayName = complaint.isAnonymous() ? "Anonymous citizen" : "Citizen";
        String maskedEmail = (canSeeMaskedContact && citizen != null) ? maskEmail(citizen.getEmail()) : null;
        String maskedMobile = (canSeeMaskedContact && citizen != null) ? maskMobile(citizen.getMobile()) : null;

        List<ComplaintTimelineItemDto> timeline = historyRepository
                .findByComplaintIdOrderByCreatedAtAsc(complaint.getId()).stream()
                .map(h -> ComplaintTimelineItemDto.builder()
                        .id(h.getId())
                        .fromStatus(h.getFromStatus())
                        .toStatus(h.getToStatus())
                        .actorRoleLabel(h.getActorRole() != null ? h.getActorRole() : "System")
                        .remarks(h.getRemarks())
                        .createdAt(h.getCreatedAt())
                        .build())
                .toList();

        List<AttachmentMetadataDto> attachments = attachmentRepository
                .findByComplaintIdOrderByUploadedAtAsc(complaint.getId()).stream()
                .map(a -> AttachmentMetadataDto.builder()
                        .id(a.getId())
                        .complaintId(a.getComplaintId())
                        .attachmentType(a.getAttachmentType())
                        .mimeType(a.getMimeType())
                        .fileSize(a.getFileSize())
                        .width(a.getWidth())
                        .height(a.getHeight())
                        .sha256(a.getSha256())
                        .magicVerified(a.isMagicVerified())
                        .citizenVisible(a.isCitizenVisible())
                        .photoLocationMatches(a.getPhotoLocationMatches())
                        .uploadedAt(a.getUploadedAt())
                        .build())
                .toList();

        List<CommentDto> comments = commentRepository
                .findByComplaintIdOrderByCreatedAtAsc(complaint.getId()).stream()
                .map(cm -> CommentDto.builder()
                        .id(cm.getId())
                        .complaintId(cm.getComplaintId())
                        .authorRoleLabel(cm.getAuthorRole() != null ? cm.getAuthorRole()
                                : (cm.isCitizenReply() ? "Citizen" : "Department Head"))
                        .message(HtmlUtils.htmlEscape(cm.getMessage()))
                        .visibility(cm.getVisibility())
                        .commentKind(cm.getCommentKind())
                        .citizenReply(cm.isCitizenReply())
                        .attachmentId(cm.getAttachmentId())
                        .createdAt(cm.getCreatedAt())
                        .build())
                .toList();

        long linkedCount = complaintRepository.findByParentComplaintIdOrderByCreatedAtAsc(complaint.getId()).size();

        Instant serverNow = clock.instant();
        int cycle = complaint.getSlaCycle() != null ? complaint.getSlaCycle() : 1;

        boolean hasAfterPhoto = attachments.stream()
                .anyMatch(a -> a.getAttachmentType() == AttachmentType.AFTER);
        var detailActions = stateMachine.computeAllowedActions(
                complaint, complaint, toActorContext(viewer, currentOfficer, department != null ? department.getName() : null), hasAfterPhoto);

        return OfficerComplaintDetailDto.builder()
                .id(complaint.getId())
                .ticketNo(complaint.getTicketNo())
                .categoryId(complaint.getCategoryId())
                .categoryName(category != null ? category.getName() : null)
                .departmentId(complaint.getDepartmentId())
                .departmentName(department != null ? department.getName() : null)
                .wardId(complaint.getWardId())
                .wardNumber(ward != null ? ward.getWardNumber() : null)
                .wardName(ward != null ? ward.getName() : null)
                .priority(complaint.getPriority())
                .status(complaint.getStatus())
                .previousStatus(complaint.getPreviousStatus())
                .statusBeforeEscalation(complaint.getStatusBeforeEscalation())
                .escalationLevel(complaint.getEscalationLevel())
                .latitude(complaint.getLocation().getY())
                .longitude(complaint.getLocation().getX())
                .accuracyMeters(complaint.getAccuracyM())
                .address(complaint.getAddressText())
                .addressSource(complaint.getAddressSource())
                .description(complaint.getDescription())
                .completionReport(complaint.getCompletionReport())
                .wardReviewNote(complaint.getWardReviewNote())
                .isAnonymous(complaint.isAnonymous())
                .affectedCount(complaint.getAffectedCount())
                .photoLocationMatches(complaint.getPhotoLocationMatches())
                .wardHeadId(complaint.getWardHeadId())
                .wardHeadName(wardHeadOfficer != null && wardHeadOfficer.getUser() != null ? wardHeadOfficer.getUser().getFullName() : null)
                .wardHeadDesignation(wardHeadOfficer != null ? wardHeadOfficer.getDesignation() : null)
                .assignedOfficerId(complaint.getAssignedOfficerId())
                .assignedOfficerName(assignedOfficer != null && assignedOfficer.getUser() != null ? assignedOfficer.getUser().getFullName() : null)
                .assignedOfficerDesignation(assignedOfficer != null ? assignedOfficer.getDesignation() : null)
                .assignedAt(complaint.getAssignedAt())
                .escalationHandlerId(complaint.getEscalationHandlerId())
                .escalationHandlerDesignation(escalationHandler != null ? escalationHandler.getDesignation() : null)
                .unassignedQueue(complaint.isUnassignedQueue())
                .needsReassignment(complaint.isNeedsReassignment())
                .slaWindowSeconds(complaint.getSlaWindowSeconds())
                .slaDueAt(complaint.getSlaDueAt())
                .slaPausedAt(complaint.getSlaPausedAt())
                .pausedDurationSeconds(complaint.getPausedDurationSeconds())
                .slaState(slaService.evaluateSlaState(complaint, serverNow))
                .slaFraction(slaService.fraction(complaint, serverNow))
                .slaCycle(cycle)
                .firstBreachedAt(complaint.getFirstBreachedAt())
                .finalBreachAt(complaint.getFinalBreachAt())
                .slaOutcome(complaint.getSlaOutcome())
                .publicSlaFlagged(complaint.isPublicSlaFlagged())
                .resolvedAt(complaint.getResolvedAt())
                .closedAt(complaint.getClosedAt())
                .version(complaint.getVersion())
                .createdAt(complaint.getCreatedAt())
                .updatedAt(complaint.getUpdatedAt())
                .serverTime(serverNow)
                .citizenDisplayName(citizenDisplayName)
                .citizenEmailMasked(maskedEmail)
                .citizenMobileMasked(maskedMobile)
                .linkedChildCount(linkedCount)
                .timeline(timeline)
                .attachments(attachments)
                .comments(comments)
                .allowedActions(detailActions.getAllowedActions())
                .blockedReasons(detailActions.getBlockedReasons())
                .build();
    }

    @Transactional
    public OfficerComplaintDetailDto assign(UUID complaintId, AssignComplaintRequest req) {
        UserPrincipal viewer = requireOfficerOrAdmin();
        Officer currentOfficer = resolveOfficer(viewer);
        Complaint complaint = loadRootComplaintOrThrow(complaintId);

        ActorContext actor = buildActorContextWithDept(viewer, currentOfficer);
        String sanitizedReason = (req.getReason() != null)
                ? textSanitizerService.sanitizePlainText(req.getReason()) : "";

        if (viewer.getRole() == Role.OFFICER && Objects.equals(viewer.getOfficerLevel(), 3) && sanitizedReason.isBlank()) {
            throw new BusinessException("Commissioner remarks are required when acting on a Level 3 escalated complaint.");
        }

        Officer targetOfficer = loadAndValidateAssignableTarget(req.getTargetOfficerId(), complaint);
        boolean wardAssignStage = complaint.getStatus() == ComplaintStatus.WARD_ASSIGNED
                || (complaint.getStatus() == ComplaintStatus.ESCALATED
                    && complaint.getWardHeadId() != null
                    && complaint.getAssignedOfficerId() == null);
        if (wardAssignStage && !Objects.equals(targetOfficer.getLevel(), 0)) {
            throw new UnprocessableEntityException("Ward Head delegation must assign an active Level 0 Field Officer.");
        }
        if (viewer.getRole() == Role.OFFICER
                && Objects.equals(viewer.getOfficerLevel(), 1)
                && !Objects.equals(targetOfficer.getWardId(), complaint.getWardId())
                && !Objects.equals(targetOfficer.getWardId(), viewer.getWardId())) {
            throw new AccessDeniedException("Ward Heads can only assign Field Officers within their own ward.");
        }

        boolean wardMatch = complaint.getWardId() != null && Objects.equals(targetOfficer.getWardId(), complaint.getWardId());
        if (!wardMatch && sanitizedReason.isBlank()) {
            throw new BusinessException("A reason is required when assigning an officer from another ward.");
        }

        UUID prevAssigned = complaint.getAssignedOfficerId();
        boolean assigningToWardHead = Objects.equals(targetOfficer.getLevel(), 1);
        var result = stateMachine.transition(complaint, TransitionCommand.builder()
                .event(ComplaintEvent.ASSIGN)
                .actor(actor)
                .targetOfficerId(targetOfficer.getId())
                .targetOfficerLevel(targetOfficer.getLevel())
                .unassignedQueueFlag(false)
                .needsReassignmentFlag(false)
                .remarks(assigningToWardHead ? "Assigned to Ward Head" : "Assigned to Field Officer")
                .internalRemark(assigningToWardHead)
                .expectedVersion(req.getVersion())
                .build());

        if (!wardMatch) {
            Ward targetWard = targetOfficer.getWardId() != null
                    ? wardRepository.findById(targetOfficer.getWardId()).orElse(null)
                    : null;
            String targetWardLabel = targetWard != null ? "Ward " + targetWard.getWardNumber() : "another ward";
            historyService.recordTransition(
                    complaint.getId(),
                    result.getToStatus(),
                    result.getToStatus(),
                    viewer.getId(),
                    actor.roleTitle(),
                    true,
                    "Cross-ward assignment (" + targetWardLabel + "): " + sanitizedReason,
                    clock.instant()
            );
        }

        if (viewer.getRole() == Role.ADMIN) {
            adminAuditService.record(
                    "BREAK_GLASS_ASSIGN",
                    "COMPLAINT",
                    complaint.getId(),
                    sanitizedReason.isBlank() ? "Super Admin break-glass assignment (no active Department Head)" : sanitizedReason,
                    Map.of("status", complaint.getStatus().name()),
                    Map.of("targetOfficerId", targetOfficer.getId().toString(), "status", result.getToStatus().name())
            );
        } else if (viewer.getRole() == Role.OFFICER && Objects.equals(viewer.getOfficerLevel(), 3)) {
            recordCommissionerAuditAndNotifyHead(complaint, "ASSIGN", sanitizedReason, prevAssigned, targetOfficer.getId());
        }

        Complaint refreshed = complaintRepository.findById(complaintId).orElse(complaint);
        if (result.getToStatus() == ComplaintStatus.WARD_ASSIGNED) {
            notificationService.notifyWardHeadDelegated(refreshed, targetOfficer.getId());
        } else {
            notificationService.notifyAssignment(refreshed, targetOfficer.getId(), result.getToStatus());
        }
        return getDetail(complaintId);
    }

    @Transactional
    public OfficerComplaintDetailDto accept(UUID complaintId, AcceptComplaintRequest req) {
        UserPrincipal viewer = requireOfficerOrAdmin();
        Officer currentOfficer = resolveOfficer(viewer);
        Complaint complaint = loadRootComplaintForHandler(complaintId, viewer, currentOfficer);

        String remarks = (req != null && req.getRemarks() != null)
                ? textSanitizerService.sanitizePlainText(req.getRemarks()) : null;

        stateMachine.transition(complaint, TransitionCommand.builder()
                .event(ComplaintEvent.ACCEPT)
                .actor(buildActorContextWithDept(viewer, currentOfficer))
                .remarks(remarks)
                .expectedVersion(req != null ? req.getVersion() : null)
                .build());

        return getDetail(complaintId);
    }

    @Transactional
    public OfficerComplaintDetailDto flagNeedsInfo(UUID complaintId, FlagNeedsInfoRequest req) {
        UserPrincipal viewer = requireOfficerOrAdmin();
        Officer currentOfficer = resolveOfficer(viewer);
        Complaint complaint = loadRootComplaintForHandler(complaintId, viewer, currentOfficer);

        if (viewer.getRole() != Role.OFFICER
                || !Objects.equals(viewer.getOfficerLevel(), 0)
                || currentOfficer == null
                || !Objects.equals(complaint.getAssignedOfficerId(), currentOfficer.getId())) {
            throw new AccessDeniedException("Only the assigned Field Officer may flag clarification needed to the Department Head.");
        }
        if (complaint.getStatus() == ComplaintStatus.RESOLVED
                || complaint.getStatus() == ComplaintStatus.CLOSED
                || complaint.getStatus() == ComplaintStatus.REJECTED) {
            throw new InvalidStateTransitionException("Cannot flag clarification on a closed or resolved complaint.");
        }

        String sanitizedMessage = textSanitizerService.sanitizePlainText(req.getMessage());
        if (sanitizedMessage.isBlank() || sanitizedMessage.length() < 3) {
            throw new BusinessException("Clarification flag message must contain at least 3 characters.");
        }

        ActorContext actor = buildActorContextWithDept(viewer, currentOfficer);
        Instant now = clock.instant();
        commentRepository.save(ComplaintComment.builder()
                .complaintId(complaint.getId())
                .userId(viewer.getId())
                .message(sanitizedMessage)
                .isCitizenReply(false)
                .visibility(CommentVisibility.INTERNAL)
                .commentKind(CommentKind.NEEDS_INFO_FLAG)
                .authorRole(actor.roleTitle())
                .createdAt(now)
                .build());

        if (complaint.getWardHeadId() != null) {
            notificationService.notifyOfficerByOfficerId(
                    complaint.getWardHeadId(),
                    complaint,
                    MailTemplate.COMPLAINT_AWAITING_ASSIGNMENT,
                    complaint.getStatus(),
                    "Ward Head",
                    "Clarification requested by Field Officer: " + complaint.getTicketNo(),
                    "Assigned Field Officer flagged ticket " + complaint.getTicketNo() + " for clarification review."
            );
        }
        officerRepository.findActiveDeptHead(complaint.getDepartmentId()).ifPresent(head ->
                notificationService.notifyOfficerByOfficerId(
                        head.getId(),
                        complaint,
                        MailTemplate.COMPLAINT_AWAITING_ASSIGNMENT,
                        complaint.getStatus(),
                        "Department Head",
                        "Clarification requested by Field Officer: " + complaint.getTicketNo(),
                        "Assigned Field Officer flagged ticket " + complaint.getTicketNo() + " for citizen clarification review."
                ));

        return getDetail(complaintId);
    }

    @Transactional
    public OfficerComplaintDetailDto completeWork(UUID complaintId, CompleteWorkRequest req) {
        UserPrincipal viewer = requireOfficerOrAdmin();
        Officer currentOfficer = resolveOfficer(viewer);
        Complaint complaint = loadRootComplaintForHandler(complaintId, viewer, currentOfficer);

        String report = (req != null && req.getCompletionReport() != null)
                ? textSanitizerService.sanitizePlainText(req.getCompletionReport()) : "";

        ActorContext actor = buildActorContextWithDept(viewer, currentOfficer);
        var result = stateMachine.transition(complaint, TransitionCommand.builder()
                .event(ComplaintEvent.COMPLETE_WORK)
                .actor(actor)
                .completionReport(report)
                .remarks(report)
                .internalRemark(true)
                .expectedVersion(req != null ? req.getVersion() : null)
                .build());

        Complaint refreshed = complaintRepository.findById(complaintId).orElse(complaint);
        if (result.getToStatus() == ComplaintStatus.AWAITING_WARD_REVIEW && refreshed.getWardHeadId() != null) {
            notificationService.notifyWorkCompletedAwaitingWardReview(refreshed, refreshed.getWardHeadId());
        } else {
            officerRepository.findActiveDeptHead(complaint.getDepartmentId()).ifPresent(head ->
                    notificationService.notifyWorkCompletedAwaitingReview(refreshed, head.getId()));
        }

        return getDetail(complaintId);
    }

    @Transactional
    public OfficerComplaintDetailDto forwardToHead(UUID complaintId, ForwardToHeadRequest req) {
        UserPrincipal viewer = requireOfficerOrAdmin();
        Officer currentOfficer = resolveOfficer(viewer);
        Complaint complaint = loadRootComplaintForHandler(complaintId, viewer, currentOfficer);

        String remarks = textSanitizerService.sanitizePlainText(req.getRemarks());
        ActorContext actor = buildActorContextWithDept(viewer, currentOfficer);
        stateMachine.transition(complaint, TransitionCommand.builder()
                .event(ComplaintEvent.FORWARD_TO_HEAD)
                .actor(actor)
                .remarks(remarks)
                .internalRemark(true)
                .expectedVersion(req.getVersion())
                .build());

        Complaint refreshed = complaintRepository.findById(complaintId).orElse(complaint);
        officerRepository.findActiveDeptHead(complaint.getDepartmentId()).ifPresent(head ->
                notificationService.notifyWardReviewForwardedToHead(refreshed, head.getId()));

        if (viewer.getRole() == Role.OFFICER && Objects.equals(viewer.getOfficerLevel(), 3)) {
            recordCommissionerAuditAndNotifyHead(complaint, "FORWARD_TO_HEAD", remarks, null, null);
        }

        return getDetail(complaintId);
    }

    @Transactional
    public OfficerComplaintDetailDto sendInfoRequest(UUID complaintId, RequestInfoRequest req) {
        UserPrincipal viewer = requireOfficerOrAdmin();
        Officer currentOfficer = resolveOfficer(viewer);
        Complaint complaint = loadRootComplaintForHandler(complaintId, viewer, currentOfficer);

        String message = textSanitizerService.sanitizePlainText(req.getMessage());
        if (message.isBlank() || message.length() < 3) {
            throw new BusinessException("Clarification message must contain at least 3 characters.");
        }

        ActorContext actor = buildActorContextWithDept(viewer, currentOfficer);
        stateMachine.transition(complaint, TransitionCommand.builder()
                .event(ComplaintEvent.SEND_INFO_REQUEST)
                .actor(actor)
                .remarks(message)
                .expectedVersion(req.getVersion())
                .build());

        commentRepository.save(ComplaintComment.builder()
                .complaintId(complaint.getId())
                .userId(viewer.getId())
                .message(message)
                .isCitizenReply(false)
                .visibility(CommentVisibility.PUBLIC)
                .commentKind(CommentKind.INFO_REQUEST)
                .authorRole(actor.roleTitle())
                .createdAt(clock.instant())
                .build());

        notificationService.notifyCitizenAndLinkedReporters(
                complaint, MailTemplate.AWAITING_INFO, ComplaintStatus.AWAITING_INFO);

        if (viewer.getRole() == Role.OFFICER && Objects.equals(viewer.getOfficerLevel(), 3)) {
            recordCommissionerAuditAndNotifyHead(complaint, "SEND_INFO_REQUEST", message, null, null);
        }

        return getDetail(complaintId);
    }

    @Transactional
    public OfficerComplaintDetailDto publishUpdate(UUID complaintId, PublishUpdateRequest req) {
        UserPrincipal viewer = requireOfficerOrAdmin();
        Officer currentOfficer = resolveOfficer(viewer);
        Complaint complaint = loadRootComplaintOrThrow(complaintId);

        if (!accessPolicy.canActAsDepartmentHeadOrEscalatedL3(complaint.getDepartmentId(), complaint.getEscalationLevel())) {
            throw new AccessDeniedException("Only the Department Head (or Commissioner on Level 3 escalated ticket) may publish citizen updates.");
        }
        if (complaint.getStatus() == ComplaintStatus.RESOLVED
                || complaint.getStatus() == ComplaintStatus.CLOSED
                || complaint.getStatus() == ComplaintStatus.REJECTED) {
            throw new InvalidStateTransitionException("Cannot publish citizen updates after ticket closure or resolution.");
        }

        String message = textSanitizerService.sanitizePlainText(req.getMessage());
        if (message.isBlank() || message.length() < 3) {
            throw new BusinessException("Public update message must contain at least 3 characters.");
        }
        if (req.getVersion() != null && !Objects.equals(complaint.getVersion(), req.getVersion())) {
            throw new com.civic.complaints.exception.ConflictException(
                    "Complaint was updated concurrently. Expected version " + complaint.getVersion() + " but received " + req.getVersion() + ".");
        }

        ActorContext actor = buildActorContextWithDept(viewer, currentOfficer);
        commentRepository.save(ComplaintComment.builder()
                .complaintId(complaint.getId())
                .userId(viewer.getId())
                .message(message)
                .isCitizenReply(false)
                .visibility(CommentVisibility.PUBLIC)
                .commentKind(CommentKind.PUBLIC_UPDATE)
                .authorRole(actor.roleTitle())
                .createdAt(clock.instant())
                .build());

        notificationService.notifyDepartmentPublicUpdate(complaint, complaint.getStatus(), actor.roleTitle());

        if (viewer.getRole() == Role.OFFICER && Objects.equals(viewer.getOfficerLevel(), 3)) {
            recordCommissionerAuditAndNotifyHead(complaint, "PUBLISH_UPDATE", message, null, null);
        }

        return getDetail(complaintId);
    }

    @Transactional
    public OfficerComplaintDetailDto approveResolution(UUID complaintId, ApproveResolutionRequest req) {
        UserPrincipal viewer = requireOfficerOrAdmin();
        Officer currentOfficer = resolveOfficer(viewer);
        Complaint complaint = loadRootComplaintForHandler(complaintId, viewer, currentOfficer);

        String remarks = textSanitizerService.sanitizePlainText(req.getRemarks());
        ActorContext actor = buildActorContextWithDept(viewer, currentOfficer);
        stateMachine.transition(complaint, TransitionCommand.builder()
                .event(ComplaintEvent.APPROVE_RESOLUTION)
                .actor(actor)
                .remarks(remarks)
                .expectedVersion(req.getVersion())
                .build());

        List<ComplaintAttachment> afterAttachments = attachmentRepository.findByComplaintIdOrderByUploadedAtAsc(complaintId)
                .stream()
                .filter(a -> a.getAttachmentType() == AttachmentType.AFTER)
                .toList();
        List<UUID> selectedIds = req.getVisibleAttachmentIds();
        if (selectedIds != null && !selectedIds.isEmpty()) {
            Set<UUID> validAfterIds = afterAttachments.stream().map(ComplaintAttachment::getId).collect(Collectors.toSet());
            for (UUID chosen : selectedIds) {
                if (!validAfterIds.contains(chosen)) {
                    throw new BusinessException("Selected attachment does not exist as an AFTER photo on this complaint.");
                }
            }
            Set<UUID> selectedSet = new HashSet<>(selectedIds);
            for (ComplaintAttachment att : afterAttachments) {
                att.setCitizenVisible(selectedSet.contains(att.getId()));
            }
        } else {
            for (ComplaintAttachment att : afterAttachments) {
                att.setCitizenVisible(true);
            }
        }
        attachmentRepository.saveAll(afterAttachments);

        notificationService.notifyCitizenAndLinkedReporters(
                complaint, MailTemplate.RESOLVED, ComplaintStatus.RESOLVED);

        if (viewer.getRole() == Role.OFFICER && Objects.equals(viewer.getOfficerLevel(), 3)) {
            recordCommissionerAuditAndNotifyHead(complaint, "APPROVE_RESOLUTION", remarks, null, null);
        }

        return getDetail(complaintId);
    }

    @Transactional
    public OfficerComplaintDetailDto returnForRework(UUID complaintId, ReturnForReworkRequest req) {
        UserPrincipal viewer = requireOfficerOrAdmin();
        Officer currentOfficer = resolveOfficer(viewer);
        Complaint complaint = loadRootComplaintForHandler(complaintId, viewer, currentOfficer);

        String remarks = textSanitizerService.sanitizePlainText(req.getRemarks());
        ActorContext actor = buildActorContextWithDept(viewer, currentOfficer);
        stateMachine.transition(complaint, TransitionCommand.builder()
                .event(ComplaintEvent.RETURN_FOR_REWORK)
                .actor(actor)
                .remarks(remarks)
                .internalRemark(true)
                .expectedVersion(req.getVersion())
                .build());

        Complaint refreshed = complaintRepository.findById(complaintId).orElse(complaint);
        if (refreshed.getAssignedOfficerId() != null) {
            notificationService.notifyReturnedForRework(refreshed, refreshed.getAssignedOfficerId());
        }

        if (viewer.getRole() == Role.OFFICER && Objects.equals(viewer.getOfficerLevel(), 3)) {
            recordCommissionerAuditAndNotifyHead(complaint, "RETURN_FOR_REWORK", remarks, null, refreshed.getAssignedOfficerId());
        }

        return getDetail(complaintId);
    }

    @Transactional
    public OfficerComplaintDetailDto reject(UUID complaintId, RejectComplaintRequest req) {
        UserPrincipal viewer = requireOfficerOrAdmin();
        Officer currentOfficer = resolveOfficer(viewer);
        Complaint complaint = loadRootComplaintForHandler(complaintId, viewer, currentOfficer);

        ComplaintStatus fromStatus = complaint.getStatus();
        String remarks = textSanitizerService.sanitizePlainText(req.getRemarks());
        stateMachine.transition(complaint, TransitionCommand.builder()
                .event(ComplaintEvent.REJECT)
                .actor(buildActorContextWithDept(viewer, currentOfficer))
                .remarks(remarks)
                .expectedVersion(req.getVersion())
                .build());

        notificationService.notifyCitizenAndLinkedReporters(
                complaint, MailTemplate.REJECTED, ComplaintStatus.REJECTED);

        if (fromStatus == ComplaintStatus.REOPENED) {
            adminAuditService.record(
                    "REJECT_REOPENED_COMPLAINT",
                    "COMPLAINT",
                    complaint.getId(),
                    remarks,
                    Map.of("status", "REOPENED", "escalationLevel", complaint.getEscalationLevel()),
                    Map.of("status", "REJECTED", "ticketNo", complaint.getTicketNo())
            );
        }

        if (viewer.getRole() == Role.OFFICER && Objects.equals(viewer.getOfficerLevel(), 3)) {
            recordCommissionerAuditAndNotifyHead(complaint, "REJECT", remarks, null, null);
        }

        return getDetail(complaintId);
    }

    @Transactional
    public OfficerComplaintDetailDto reassign(UUID complaintId, ReassignComplaintRequest req) {
        UserPrincipal viewer = requireOfficerOrAdmin();
        Officer currentOfficer = resolveOfficer(viewer);
        Complaint complaint = loadRootComplaintOrThrow(complaintId);

        UUID currentOfficerId = currentOfficer != null ? currentOfficer.getId() : null;
        if (!accessPolicy.canReassignInScope(
                complaint.getDepartmentId(), complaint.getWardId(), complaint.getWardHeadId(),
                complaint.getEscalationLevel(), currentOfficerId)) {
            throw new AccessDeniedException("Only the Department Head, Ward Head, or Level 3 escalated Commissioner may reassign complaints.");
        }

        Officer targetOfficer = loadAndValidateAssignableTarget(req.getTargetOfficerId(), complaint);
        if (complaint.getStatus() != ComplaintStatus.WARD_ASSIGNED && !Objects.equals(targetOfficer.getLevel(), 0)) {
            throw new UnprocessableEntityException("Reassignment in this stage must target an active Level 0 Field Officer.");
        }
        if (viewer.getRole() == Role.OFFICER && Objects.equals(viewer.getOfficerLevel(), 1)
                && !Objects.equals(targetOfficer.getWardId(), viewer.getWardId())
                && !Objects.equals(targetOfficer.getWardId(), complaint.getWardId())) {
            throw new AccessDeniedException("Ward Heads can only reassign within their own ward.");
        }

        String remarks = textSanitizerService.sanitizePlainText(req.getRemarks());
        boolean wardMatch = complaint.getWardId() != null && Objects.equals(targetOfficer.getWardId(), complaint.getWardId());
        ActorContext actor = buildActorContextWithDept(viewer, currentOfficer);

        UUID prevAssigned = complaint.getAssignedOfficerId();
        var result = stateMachine.transition(complaint, TransitionCommand.builder()
                .event(ComplaintEvent.REASSIGN)
                .actor(actor)
                .targetOfficerId(targetOfficer.getId())
                .targetOfficerLevel(targetOfficer.getLevel())
                .unassignedQueueFlag(false)
                .needsReassignmentFlag(false)
                .remarks(wardMatch ? remarks : (Objects.equals(targetOfficer.getLevel(), 1) ? "Reassigned to Ward Head" : "Reassigned to Field Officer"))
                .internalRemark(false)
                .expectedVersion(req.getVersion())
                .build());

        if (!wardMatch) {
            Ward targetWard = targetOfficer.getWardId() != null
                    ? wardRepository.findById(targetOfficer.getWardId()).orElse(null)
                    : null;
            String targetWardLabel = targetWard != null ? "Ward " + targetWard.getWardNumber() : "another ward";
            historyService.recordTransition(
                    complaint.getId(),
                    result.getToStatus(),
                    result.getToStatus(),
                    viewer.getId(),
                    actor.roleTitle(),
                    true,
                    "Cross-ward reassignment (" + targetWardLabel + "): " + remarks,
                    clock.instant()
            );
        }

        if (viewer.getRole() == Role.OFFICER && Objects.equals(viewer.getOfficerLevel(), 3)) {
            recordCommissionerAuditAndNotifyHead(complaint, "REASSIGN", remarks, prevAssigned, targetOfficer.getId());
        }

        Complaint refreshed = complaintRepository.findById(complaintId).orElse(complaint);
        notificationService.notifyAssignment(refreshed, targetOfficer.getId(), result.getToStatus());

        return getDetail(complaintId);
    }

    @Transactional(readOnly = true)
    public List<ReassignmentCandidateDto> listReassignmentCandidates(UUID complaintId) {
        UserPrincipal viewer = requireOfficerOrAdmin();
        Officer currentOfficer = resolveOfficer(viewer);
        Complaint complaint = loadRootComplaintOrThrow(complaintId);

        UUID currentOfficerId = currentOfficer != null ? currentOfficer.getId() : null;
        boolean canViewCandidates = accessPolicy.canReassignInScope(
                complaint.getDepartmentId(), complaint.getWardId(), complaint.getWardHeadId(),
                complaint.getEscalationLevel(), currentOfficerId)
                || (viewer.getRole() == Role.OFFICER && Objects.equals(viewer.getOfficerLevel(), 3))
                || (viewer.getRole() == Role.ADMIN && officerRepository.findActiveDeptHeads(complaint.getDepartmentId()).isEmpty());
        if (!canViewCandidates) {
            throw new AccessDeniedException("Not authorized to list assignment candidates for this complaint.");
        }

        boolean callerIsWardSupervisor = viewer.getRole() == Role.OFFICER
                && Objects.equals(viewer.getOfficerLevel(), 1);

        List<Integer> allowedLevels;
        if (complaint.getStatus() == ComplaintStatus.SUBMITTED
                || complaint.getStatus() == ComplaintStatus.REOPENED
                || (complaint.getStatus() == ComplaintStatus.ESCALATED
                    && complaint.getWardHeadId() == null
                    && complaint.getAssignedOfficerId() == null)) {
            allowedLevels = List.of(1, 0);
        } else if (complaint.getStatus() == ComplaintStatus.WARD_ASSIGNED) {
            allowedLevels = callerIsWardSupervisor ? List.of(0) : List.of(0, 1);
        } else {
            allowedLevels = List.of(0);
        }

        UUID excludeId = complaint.getStatus() == ComplaintStatus.WARD_ASSIGNED && !callerIsWardSupervisor
                ? complaint.getWardHeadId()
                : complaint.getAssignedOfficerId();

        List<OfficerRepository.FieldOfficerCandidateRow> rows = officerRepository.findAssignmentCandidatesByLevels(
                complaint.getDepartmentId(),
                complaint.getWardId(),
                allowedLevels,
                excludeId);

        if (callerIsWardSupervisor) {
            rows = rows.stream()
                    .filter(r -> Objects.equals(r.getWardId(), viewer.getWardId())
                            || Objects.equals(r.getWardId(), complaint.getWardId()))
                    .toList();
        }

        List<ReassignmentCandidateDto> result = new ArrayList<>(rows.size());
        boolean markedSuggested = false;
        for (OfficerRepository.FieldOfficerCandidateRow r : rows) {
            boolean isSuggested = !markedSuggested && r.getWardMatch();
            if (isSuggested) {
                markedSuggested = true;
            }
            result.add(ReassignmentCandidateDto.builder()
                    .id(r.getId())
                    .displayName(r.getDisplayName())
                    .level(r.getLevel())
                    .designation(r.getDesignation())
                    .wardId(r.getWardId())
                    .wardName(r.getWardName())
                    .wardNumber(r.getWardNumber())
                    .wardMatch(r.getWardMatch())
                    .suggested(isSuggested)
                    .openComplaintCount(r.getOpenComplaintCount())
                    .build());
        }
        return result;
    }

    @Transactional
    public List<AttachmentMetadataDto> uploadAfterAttachments(
            UUID complaintId,
            AttachmentType type,
            List<MultipartFile> files) {

        if (type != AttachmentType.AFTER) {
            throw new BusinessException("Officer attachment uploads must specify type=AFTER.");
        }
        UserPrincipal viewer = requireOfficerOrAdmin();
        Officer currentOfficer = resolveOfficer(viewer);
        Complaint complaint = loadRootComplaintForHandler(complaintId, viewer, currentOfficer);

        if (viewer.getRole() != Role.OFFICER
                || !Objects.equals(viewer.getOfficerLevel(), 0)
                || currentOfficer == null
                || !Objects.equals(complaint.getAssignedOfficerId(), currentOfficer.getId())) {
            throw new AccessDeniedException("Only the assigned Field Officer may upload AFTER resolution photos.");
        }
        if (complaint.getStatus() == ComplaintStatus.AWAITING_REVIEW
                || complaint.getStatus() == ComplaintStatus.RESOLVED
                || complaint.getStatus() == ComplaintStatus.CLOSED
                || complaint.getStatus() == ComplaintStatus.REJECTED) {
            throw new InvalidStateTransitionException(
                    "AFTER photos cannot be uploaded in status " + complaint.getStatus() + ".");
        }

        if (files == null || files.isEmpty()) {
            throw new BusinessException("At least one AFTER image file is required.");
        }
        if (files.size() > maxFilesPerUpload) {
            throw new BusinessException("Maximum " + maxFilesPerUpload + " AFTER images can be uploaded per request.");
        }
        long existingAfterCount = attachmentRepository.countByComplaintIdAndAttachmentType(complaintId, AttachmentType.AFTER);
        if (existingAfterCount + files.size() > 6) {
            throw new BusinessException("Maximum number of AFTER attachments exceeded for this complaint.");
        }

        long totalSize = 0L;
        for (MultipartFile f : files) {
            totalSize += (f != null ? Math.max(0L, f.getSize()) : 0L);
        }
        if (totalSize > maxTotalBytes) {
            throw new PayloadTooLargeException("Total uploaded photo size exceeds allowed limit.");
        }

        double lat = complaint.getLocation().getY();
        double lng = complaint.getLocation().getX();

        List<ProcessedImage> processed = new ArrayList<>();
        for (MultipartFile file : files) {
            processed.add(imageProcessingService.process(file, lat, lng));
        }

        List<StoredFilePair> storedPairs = new ArrayList<>();
        for (ProcessedImage img : processed) {
            storedPairs.add(storageService.storeComplaintPhoto(
                    img.fullBytes(), img.format().extension(), img.thumbnailBytes()));
        }

        if (TransactionSynchronizationManager.isSynchronizationActive()) {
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

        Instant now = clock.instant();
        List<AttachmentMetadataDto> savedDtos = new ArrayList<>();
        for (int i = 0; i < processed.size(); i++) {
            ProcessedImage img = processed.get(i);
            StoredFilePair pair = storedPairs.get(i);
            ComplaintAttachment saved = attachmentRepository.save(ComplaintAttachment.builder()
                    .complaintId(complaint.getId())
                    .storedFilename(pair.storedFilename())
                    .thumbnailFilename(pair.thumbnailFilename())
                    .originalFilename(img.sanitizedOriginalFilename())
                    .mimeType(img.format().mimeType())
                    .fileSize((long) img.fullBytes().length)
                    .attachmentType(AttachmentType.AFTER)
                    .sha256(img.sha256())
                    .width(img.width())
                    .height(img.height())
                    .magicVerified(true)
                    .citizenVisible(false)
                    .photoLocationMatches(img.photoLocationMatches())
                    .uploadedAt(now)
                    .build());

            savedDtos.add(AttachmentMetadataDto.builder()
                    .id(saved.getId())
                    .complaintId(saved.getComplaintId())
                    .attachmentType(saved.getAttachmentType())
                    .mimeType(saved.getMimeType())
                    .fileSize(saved.getFileSize())
                    .width(saved.getWidth())
                    .height(saved.getHeight())
                    .sha256(saved.getSha256())
                    .magicVerified(saved.isMagicVerified())
                    .citizenVisible(saved.isCitizenVisible())
                    .photoLocationMatches(saved.getPhotoLocationMatches())
                    .uploadedAt(saved.getUploadedAt())
                    .build());
        }
        return savedDtos;
    }

    @Transactional(readOnly = true)
    public DashboardSummaryDto getDashboardSummary() {
        UserPrincipal viewer = requireOfficerOrAdmin();
        Officer currentOfficer = resolveOfficer(viewer);

        Specification<Complaint> scopeSpec = buildScopedSpecification(
                viewer, currentOfficer, null, null, null, null, null, null, null, null, null);
        List<Complaint> scopedComplaints = complaintRepository.findAll(scopeSpec);

        Map<ComplaintStatus, Long> byStatus = new EnumMap<>(ComplaintStatus.class);
        for (ComplaintStatus st : ComplaintStatus.values()) {
            byStatus.put(st, 0L);
        }

        Map<String, Long> bySlaUrgency = new LinkedHashMap<>();
        bySlaUrgency.put("BREACHED", 0L);
        bySlaUrgency.put("CRITICAL_90_PLUS", 0L);
        bySlaUrgency.put("WARNING_75_TO_90", 0L);
        bySlaUrgency.put("ON_TRACK", 0L);
        bySlaUrgency.put("PAUSED", 0L);
        bySlaUrgency.put("COMPLETED", 0L);

        Map<SlaState, Long> bySlaState = new EnumMap<>(SlaState.class);
        for (SlaState s : SlaState.values()) {
            bySlaState.put(s, 0L);
        }

        long totalOpen = 0L;
        long assignedToMe = 0L;
        long escalatedToMe = 0L;
        long unassignedQueue = 0L;
        Instant now = clock.instant();

        for (Complaint c : scopedComplaints) {
            byStatus.merge(c.getStatus(), 1L, Long::sum);
            boolean isTerminalOrResolved = c.getStatus() == ComplaintStatus.RESOLVED
                    || c.getStatus() == ComplaintStatus.CLOSED
                    || c.getStatus() == ComplaintStatus.REJECTED;

            if (isTerminalOrResolved) {
                bySlaUrgency.merge("COMPLETED", 1L, Long::sum);
                continue;
            }

            totalOpen++;
            if (currentOfficer != null && (Objects.equals(c.getAssignedOfficerId(), currentOfficer.getId())
                    || (Objects.equals(c.getWardHeadId(), currentOfficer.getId())
                        && (c.getStatus() == ComplaintStatus.WARD_ASSIGNED
                            || c.getStatus() == ComplaintStatus.AWAITING_WARD_REVIEW)))) {
                assignedToMe++;
            }
            if (currentOfficer != null && Objects.equals(c.getEscalationHandlerId(), currentOfficer.getId())) {
                escalatedToMe++;
            }
            if (c.isUnassignedQueue()) {
                unassignedQueue++;
            }

            SlaState slaState = slaService.evaluateSlaState(c, now);
            bySlaState.merge(slaState, 1L, Long::sum);
            switch (slaState) {
                case PAUSED -> bySlaUrgency.merge("PAUSED", 1L, Long::sum);
                case BREACHED -> bySlaUrgency.merge("BREACHED", 1L, Long::sum);
                case URGENT_90 -> bySlaUrgency.merge("CRITICAL_90_PLUS", 1L, Long::sum);
                case WARNING_75 -> bySlaUrgency.merge("WARNING_75_TO_90", 1L, Long::sum);
                case ON_TRACK -> bySlaUrgency.merge("ON_TRACK", 1L, Long::sum);
            }
        }

        return DashboardSummaryDto.builder()
                .totalOpen(totalOpen)
                .assignedToMe(assignedToMe)
                .escalatedToMe(escalatedToMe)
                .unassignedQueue(unassignedQueue)
                .byStatus(byStatus)
                .bySlaUrgency(bySlaUrgency)
                .bySlaState(bySlaState)
                .serverTime(now)
                .build();
    }

    private Specification<Complaint> buildScopedSpecification(
            UserPrincipal viewer,
            Officer currentOfficer,
            ComplaintStatus status,
            PriorityLevel priority,
            UUID wardId,
            UUID categoryId,
            Integer escalationLevel,
            Boolean assignedToMe,
            Boolean escalatedToMe,
            Boolean unassignedQueue,
            String ticketNo) {

        return (root, query, cb) -> {
            List<Predicate> p = new ArrayList<>();
            p.add(cb.isNull(root.get("parentComplaintId")));

            if (viewer.getRole() == Role.OFFICER) {
                int lvl = viewer.getOfficerLevel() != null ? viewer.getOfficerLevel() : 0;
                if (lvl == 0) {
                    UUID offId = currentOfficer != null ? currentOfficer.getId() : UUID.randomUUID();
                    // Level 0 sees only complaints currently assigned to them (including cross-ward assignments)
                    p.add(cb.equal(root.get("assignedOfficerId"), offId));
                } else if (lvl == 1) {
                    p.add(cb.equal(root.get("departmentId"), viewer.getDepartmentId()));
                    UUID offId = currentOfficer != null ? currentOfficer.getId() : UUID.randomUUID();
                    p.add(cb.or(
                            cb.equal(root.get("wardHeadId"), offId),
                            cb.equal(root.get("escalationHandlerId"), offId),
                            cb.and(
                                    cb.isNull(root.get("wardHeadId")),
                                    cb.equal(root.get("wardId"), viewer.getWardId()),
                                    cb.not(root.get("status").in(ComplaintStatus.SUBMITTED, ComplaintStatus.REOPENED))
                            )
                    ));
                } else if (lvl == 2) {
                    p.add(cb.equal(root.get("departmentId"), viewer.getDepartmentId()));
                }
            }

            if (status != null) {
                p.add(cb.equal(root.get("status"), status));
            }
            if (priority != null) {
                p.add(cb.equal(root.get("priority"), priority));
            }
            if (wardId != null) {
                p.add(cb.equal(root.get("wardId"), wardId));
            }
            if (categoryId != null) {
                p.add(cb.equal(root.get("categoryId"), categoryId));
            }
            if (escalationLevel != null) {
                p.add(cb.equal(root.get("escalationLevel"), escalationLevel));
            }
            if (Boolean.TRUE.equals(assignedToMe)) {
                UUID offId = currentOfficer != null ? currentOfficer.getId() : UUID.randomUUID();
                p.add(cb.or(
                        cb.equal(root.get("assignedOfficerId"), offId),
                        cb.and(
                                cb.equal(root.get("wardHeadId"), offId),
                                root.get("status").in(ComplaintStatus.WARD_ASSIGNED, ComplaintStatus.AWAITING_WARD_REVIEW)
                        )
                ));
            }
            if (Boolean.TRUE.equals(escalatedToMe)) {
                UUID offId = currentOfficer != null ? currentOfficer.getId() : UUID.randomUUID();
                p.add(cb.equal(root.get("escalationHandlerId"), offId));
            }
            if (Boolean.TRUE.equals(unassignedQueue)) {
                p.add(cb.isTrue(root.get("unassignedQueue")));
            }
            if (ticketNo != null && !ticketNo.isBlank()) {
                p.add(cb.like(cb.upper(root.get("ticketNo")), "%" + ticketNo.trim().toUpperCase(Locale.ROOT) + "%"));
            }
            return cb.and(p.toArray(new Predicate[0]));
        };
    }

    private Officer loadAndValidateAssignableTarget(UUID targetOfficerId, Complaint complaint) {
        Officer targetOfficer = officerRepository.findById(targetOfficerId)
                .orElseThrow(() -> new ResourceNotFoundException("Target officer not found"));
        if (targetOfficer.getUser() == null || !targetOfficer.getUser().isActive() || !targetOfficer.isActive()) {
            throw new UnprocessableEntityException("Target officer account is inactive.");
        }
        if (!Objects.equals(targetOfficer.getDepartmentId(), complaint.getDepartmentId())) {
            throw new UnprocessableEntityException("Target officer must belong to the same department as the complaint.");
        }
        Integer lvl = targetOfficer.getLevel();
        if (lvl == null || (lvl != 0 && lvl != 1)) {
            throw new UnprocessableEntityException("Complaints can only be assigned to active Level 1 Ward Heads or Level 0 Field Officers.");
        }
        return targetOfficer;
    }

    private void recordCommissionerAuditAndNotifyHead(
            Complaint complaint,
            String actionName,
            String reason,
            UUID previousOfficerId,
            UUID nextOfficerId) {
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("status", complaint.getStatus().name());
        before.put("escalationLevel", complaint.getEscalationLevel());
        if (previousOfficerId != null) before.put("assignedOfficerId", previousOfficerId.toString());

        Map<String, Object> after = new LinkedHashMap<>();
        after.put("action", actionName);
        after.put("ticketNo", complaint.getTicketNo());
        if (nextOfficerId != null) after.put("assignedOfficerId", nextOfficerId.toString());

        adminAuditService.record("COMMISSIONER_" + actionName, "COMPLAINT", complaint.getId(), reason, before, after);
        officerRepository.findActiveDeptHead(complaint.getDepartmentId()).ifPresent(head ->
                notificationService.notifyDeptHeadCommissionerAction(complaint, head.getId(), actionName));
    }

    private Complaint loadRootComplaintOrThrow(UUID complaintId) {
        Complaint complaint = complaintRepository.findById(complaintId)
                .orElseThrow(() -> new ResourceNotFoundException("Complaint not found"));
        if (complaint.getParentComplaintId() != null) {
            throw new InvalidStateTransitionException(
                    "Officers must view and act on the parent root complaint rather than linked child reports.");
        }
        return complaint;
    }

    private Complaint loadRootComplaintForHandler(UUID complaintId, UserPrincipal viewer, Officer currentOfficer) {
        Complaint complaint = loadRootComplaintOrThrow(complaintId);
        UUID currentOfficerId = currentOfficer != null ? currentOfficer.getId() : null;
        if (!accessPolicy.canAccessComplaintAsHandler(
                complaint.getDepartmentId(),
                complaint.getWardId(),
                complaint.getWardHeadId(),
                complaint.getAssignedOfficerId(),
                currentOfficerId)) {
            throw new AccessDeniedException("Complaint is outside your department, ward, or assignment scope.");
        }
        return complaint;
    }

    private Complaint loadRootComplaintForOfficerRead(UUID complaintId, UserPrincipal viewer, Officer currentOfficer) {
        Complaint complaint = loadRootComplaintOrThrow(complaintId);
        UUID currentOfficerId = currentOfficer != null ? currentOfficer.getId() : null;
        if (!accessPolicy.canAccessComplaintAsHandler(
                complaint.getDepartmentId(),
                complaint.getWardId(),
                complaint.getWardHeadId(),
                complaint.getAssignedOfficerId(),
                currentOfficerId)) {
            throw new AccessDeniedException("Complaint is outside your department, ward, or assignment scope.");
        }
        return complaint;
    }

    private UserPrincipal requireOfficerOrAdmin() {
        UserPrincipal viewer = accessPolicy.currentUser();
        if (viewer == null || (viewer.getRole() != Role.OFFICER && viewer.getRole() != Role.ADMIN)) {
            throw new AccessDeniedException("Officer or Admin credentials required.");
        }
        return viewer;
    }

    private Officer resolveOfficer(UserPrincipal principal) {
        if (principal.getRole() != Role.OFFICER) {
            return null;
        }
        return officerRepository.findByUserId(principal.getId()).orElse(null);
    }

    private ActorContext buildActorContextWithDept(UserPrincipal viewer, Officer officer) {
        String deptName = (officer != null && officer.getDepartmentId() != null)
                ? departmentRepository.findById(officer.getDepartmentId()).map(Department::getName).orElse(null)
                : null;
        return toActorContext(viewer, officer, deptName);
    }

    private ActorContext toActorContext(UserPrincipal viewer, Officer officer, String departmentName) {
        return ActorContext.builder()
                .systemActor(false)
                .userId(viewer.getId())
                .role(viewer.getRole())
                .officerId(officer != null ? officer.getId() : null)
                .officerLevel(viewer.getOfficerLevel())
                .departmentId(viewer.getDepartmentId())
                .wardId(viewer.getWardId())
                .departmentName(departmentName)
                .build();
    }

    private String maskEmail(String email) {
        if (email == null || email.isBlank() || !email.contains("@")) {
            return null;
        }
        int at = email.indexOf('@');
        return email.charAt(0) + "***" + email.substring(at);
    }

    private String maskMobile(String mobile) {
        if (mobile == null || mobile.isBlank()) {
            return null;
        }
        String digits = mobile.replaceAll("[^0-9]", "");
        if (digits.length() >= 10) {
            String last10 = digits.substring(digits.length() - 10);
            return last10.substring(0, 2) + "*****" + last10.substring(last10.length() - 2);
        }
        if (digits.length() >= 4) {
            return digits.substring(0, 1) + "***" + digits.substring(digits.length() - 1);
        }
        return "***";
    }
}
