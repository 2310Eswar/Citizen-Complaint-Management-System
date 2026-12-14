package com.civic.complaints.service.complaint;

import com.civic.complaints.dto.admin.PageResponse;
import com.civic.complaints.dto.complaint.CommentDtos.CommentDto;
import com.civic.complaints.dto.complaint.ComplaintDetailDto;
import com.civic.complaints.dto.complaint.ComplaintDetailDto.AttachmentMetadataDto;
import com.civic.complaints.dto.complaint.ComplaintDetailDto.ComplaintTimelineItemDto;
import com.civic.complaints.dto.complaint.ComplaintDetailDto.LinkedReportSummaryDto;
import com.civic.complaints.dto.complaint.ComplaintSummaryDto;
import com.civic.complaints.dto.complaint.NearbyCandidateDto;
import com.civic.complaints.entity.*;
import com.civic.complaints.exception.ResourceNotFoundException;
import com.civic.complaints.repository.*;
import com.civic.complaints.repository.ComplaintRepository.NearbyComplaintRow;
import com.civic.complaints.security.AccessPolicy;
import com.civic.complaints.security.RateLimitService;
import com.civic.complaints.security.UserPrincipal;
import com.civic.complaints.service.admin.AdminSupport;
import com.civic.complaints.service.sla.SlaService;
import com.civic.complaints.service.workflow.ComplaintStateMachine;
import com.civic.complaints.service.workflow.ComplaintStateMachine.ActorContext;
import com.civic.complaints.service.workflow.ComplaintStateMachine.AllowedActionsSummary;
import com.civic.complaints.service.workflow.WorkflowNotificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.HtmlUtils;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class ComplaintQueryService {

    private static final Map<String, String> SQL_SORT_COLUMNS = Map.of(
            "createdAt", "created_at",
            "updatedAt", "updated_at",
            "ticketNo", "ticket_no",
            "status", "status",
            "slaDueAt", "sla_due_at",
            "affectedCount", "affected_count"
    );

    private final ComplaintRepository complaintRepository;
    private final ComplaintAttachmentRepository attachmentRepository;
    private final ComplaintHistoryRepository historyRepository;
    private final ComplaintCommentRepository commentRepository;
    private final OfficerRepository officerRepository;
    private final EscalationRepository escalationRepository;
    private final CategoryRepository categoryRepository;
    private final DepartmentRepository departmentRepository;
    private final WardRepository wardRepository;
    private final UserRepository userRepository;
    private final GeoValidationService geoValidationService;
    private final RateLimitService rateLimitService;
    private final AccessPolicy accessPolicy;
    private final AdminSupport adminSupport;
    private final SlaService slaService;
    private final ComplaintStateMachine stateMachine;
    private final Clock clock;

    @Value("${app.complaints.duplicate-radius-meters:50.0}")
    private double duplicateRadiusMeters;

    @Value("${app.complaints.nearby-rate-limit-per-min:30}")
    private int nearbyRateLimitPerMin;

    @Value("${app.pagination.max-page-size:50}")
    private int maxPageSize;

    @Transactional(readOnly = true)
    public List<NearbyCandidateDto> findNearbyCandidates(Double lat, Double lng, UUID categoryId, UserPrincipal principal) {
        String ip = adminSupport.resolveClientIp();
        rateLimitService.checkWindowLimit(
                "complaint:nearby:user:" + principal.getId(),
                nearbyRateLimitPerMin,
                Duration.ofMinutes(1),
                "Too many nearby lookup requests.");
        rateLimitService.checkWindowLimit(
                "complaint:nearby:ip:" + ip,
                nearbyRateLimitPerMin * 2,
                Duration.ofMinutes(1),
                "Too many nearby lookup requests from this network.");

        geoValidationService.validateCoordinates(lat, lng);
        if (categoryId == null || !categoryRepository.existsById(categoryId)) {
            throw new ResourceNotFoundException("Complaint category not found");
        }

        List<NearbyComplaintRow> rows = complaintRepository.findNearbyOpenCandidates(
                categoryId, lng, lat, duplicateRadiusMeters);

        return rows.stream()
                .map(row -> NearbyCandidateDto.builder()
                        .ticketNo(row.getTicketNo())
                        .category(row.getCategoryName())
                        .status(WorkflowNotificationService.projectCitizenStatus(ComplaintStatus.valueOf(row.getStatus())))
                        .affectedCount(row.getAffectedCount())
                        .distanceMeters(roundToNearest10Meters(row.getDistanceMeters()))
                        .build())
                .toList();
    }

    @Transactional(readOnly = true)
    public PageResponse<ComplaintSummaryDto> listMyComplaints(
            UUID citizenId,
            ComplaintStatus statusFilter,
            String ticketNo,
            int page,
            int size,
            String sortBy,
            String direction) {

        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(1, size), maxPageSize);
        String sqlCol = SQL_SORT_COLUMNS.getOrDefault(sortBy, "created_at");
        Sort.Direction dir = "asc".equalsIgnoreCase(direction) ? Sort.Direction.ASC : Sort.Direction.DESC;
        Pageable pageable = PageRequest.of(safePage, safeSize, Sort.by(dir, sqlCol));

        String ticketQuery = (ticketNo == null || ticketNo.isBlank()) ? null : ticketNo.trim();
        String statusStr = statusFilter != null ? statusFilter.name() : null;

        Page<Complaint> results = complaintRepository.findCitizenComplaints(citizenId, statusStr, ticketQuery, pageable);
        List<Complaint> rows = results.getContent();
        if (rows.isEmpty()) {
            return PageResponse.from(results.map(c -> null));
        }

        Set<UUID> parentIds = rows.stream()
                .map(Complaint::getParentComplaintId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<UUID, Complaint> parentsById = parentIds.isEmpty()
                ? Map.of()
                : complaintRepository.findAllById(parentIds).stream()
                        .collect(Collectors.toMap(Complaint::getId, Function.identity()));

        Map<UUID, Category> categories = categoryRepository.findAllById(
                rows.stream().map(Complaint::getCategoryId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(Category::getId, Function.identity()));

        Map<UUID, Department> departments = departmentRepository.findAllById(
                rows.stream().map(Complaint::getDepartmentId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(Department::getId, Function.identity()));

        Set<UUID> wardIds = rows.stream().map(Complaint::getWardId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<UUID, Ward> wards = wardIds.isEmpty()
                ? Map.of()
                : wardRepository.findAllById(wardIds).stream().collect(Collectors.toMap(Ward::getId, Function.identity()));

        List<UUID> complaintIds = rows.stream().map(Complaint::getId).toList();
        Map<UUID, List<ComplaintAttachment>> attachmentsByComplaint = attachmentRepository
                .findByComplaintIdInOrderByUploadedAtAsc(complaintIds).stream()
                .collect(Collectors.groupingBy(ComplaintAttachment::getComplaintId));

        Instant serverNow = clock.instant();
        Page<ComplaintSummaryDto> mapped = results.map(c -> {
            Complaint parent = (c.getParentComplaintId() != null) ? parentsById.get(c.getParentComplaintId()) : null;
            Complaint effective = (parent != null) ? parent : c;
            List<ComplaintAttachment> atts = attachmentsByComplaint.getOrDefault(c.getId(), List.of()).stream()
                    .filter(ComplaintAttachment::isCitizenVisible)
                    .toList();
            int effectiveCycle = effective.getSlaCycle() != null ? effective.getSlaCycle() : 1;

            return ComplaintSummaryDto.builder()
                    .id(c.getId())
                    .ticketNo(c.getTicketNo())
                    .merged(parent != null)
                    .parentComplaintId(c.getParentComplaintId())
                    .parentTicketNo(parent != null ? parent.getTicketNo() : null)
                    .categoryId(c.getCategoryId())
                    .categoryName(Optional.ofNullable(categories.get(c.getCategoryId())).map(Category::getName).orElse(null))
                    .departmentId(c.getDepartmentId())
                    .departmentName(Optional.ofNullable(departments.get(c.getDepartmentId())).map(Department::getName).orElse(null))
                    .wardId(c.getWardId())
                    .wardName(c.getWardId() != null && wards.get(c.getWardId()) != null ? wards.get(c.getWardId()).getName() : null)
                    .status(WorkflowNotificationService.projectCitizenStatus(effective.getStatus()))
                    .priority(effective.getPriority())
                    .escalationLevel(effective.getEscalationLevel())
                    .affectedCount(effective.getAffectedCount())
                    .slaDueAt(effective.getSlaDueAt())
                    .slaWindowSeconds(effective.getSlaWindowSeconds())
                    .slaState(slaService.evaluateSlaState(effective, serverNow))
                    .slaFraction(slaService.fraction(effective, serverNow))
                    .slaCycle(effectiveCycle)
                    .slaOutcome(effective.getSlaOutcome())
                    .photoLocationMatches(c.getPhotoLocationMatches())
                    .isAnonymous(c.isAnonymous())
                    .attachmentCount(atts.size())
                    .thumbnailAttachmentId(atts.isEmpty() ? null : atts.get(0).getId())
                    .createdAt(c.getCreatedAt())
                    .updatedAt(effective.getUpdatedAt())
                    .serverTime(serverNow)
                    .build();
        });
        return PageResponse.from(mapped);
    }

    @Transactional(readOnly = true)
    public ComplaintDetailDto getComplaintDetail(UUID complaintId, UserPrincipal viewer) {
        Complaint complaint = complaintRepository.findById(complaintId)
                .orElseThrow(() -> new ResourceNotFoundException("Complaint not found"));

        boolean isOwner = complaint.getCitizenId().equals(viewer.getId());
        boolean canOfficerOrAdminAccess = false;
        if (!isOwner && viewer.getRole() != Role.CITIZEN) {
            if (viewer.getRole() == Role.OFFICER) {
                UUID officerId = officerRepository.findByUserId(viewer.getId()).map(Officer::getId).orElse(null);
                canOfficerOrAdminAccess = accessPolicy.canAccessComplaintAsHandler(
                        complaint.getDepartmentId(), complaint.getWardId(), complaint.getWardHeadId(), complaint.getAssignedOfficerId(), officerId);
            } else {
                canOfficerOrAdminAccess = accessPolicy.canAccessComplaint(
                        complaint.getCitizenId(), complaint.getDepartmentId(), complaint.getWardId());
            }
        }

        Optional<Complaint> viewerChildOfThisParent = Optional.empty();
        if (!isOwner && !canOfficerOrAdminAccess && complaint.getParentComplaintId() == null) {
            viewerChildOfThisParent = complaintRepository.findByParentComplaintIdAndCitizenId(complaint.getId(), viewer.getId());
        }
        boolean isLinkedParentViewer = viewerChildOfThisParent.isPresent();

        if (!isOwner && !canOfficerOrAdminAccess && !isLinkedParentViewer) {
            if (viewer.getRole() == Role.CITIZEN) {
                // Cross-citizen complaint access strictly returns 404, not 403
                throw new ResourceNotFoundException("Complaint not found");
            }
            throw new AccessDeniedException("Access denied");
        }

        Complaint parent = (complaint.getParentComplaintId() != null)
                ? complaintRepository.findById(complaint.getParentComplaintId()).orElse(null)
                : null;
        Complaint effective = (parent != null) ? parent : complaint;

        Category category = categoryRepository.findById(complaint.getCategoryId()).orElse(null);
        Department department = departmentRepository.findById(complaint.getDepartmentId()).orElse(null);
        Ward ward = (complaint.getWardId() != null) ? wardRepository.findById(complaint.getWardId()).orElse(null) : null;

        // Anonymous & cross-reporter privacy masking
        boolean hideCitizenIdentity = !isOwner && (complaint.isAnonymous() || isLinkedParentViewer);
        UUID exposedCitizenId = hideCitizenIdentity ? null : complaint.getCitizenId();
        String citizenDisplayName;
        if (hideCitizenIdentity) {
            citizenDisplayName = "Anonymous citizen";
        } else {
            citizenDisplayName = userRepository.findById(complaint.getCitizenId())
                    .map(User::getFullName)
                    .orElse("Citizen");
        }

        // Child reads timeline from parent so reporters always see the authoritative parent progress
        List<ComplaintHistory> historyRows = (parent != null)
                ? historyRepository.findByComplaintIdOrderByCreatedAtAsc(parent.getId())
                : historyRepository.findByComplaintIdOrderByCreatedAtAsc(complaint.getId());

        Map<UUID, User> historyActors = loadUsersSafely(historyRows.stream()
                .map(ComplaintHistory::getChangedByUserId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet()));

        boolean isCitizenViewer = viewer.getRole() == Role.CITIZEN;
        List<ComplaintTimelineItemDto> timeline = historyRows.stream()
                .filter(h -> !isCitizenViewer || !h.isInternal())
                .map(h -> ComplaintTimelineItemDto.builder()
                        .id(h.getId())
                        .fromStatus(isCitizenViewer ? WorkflowNotificationService.projectCitizenStatus(h.getFromStatus()) : h.getFromStatus())
                        .toStatus(isCitizenViewer ? WorkflowNotificationService.projectCitizenStatus(h.getToStatus()) : h.getToStatus())
                        .actorRoleLabel(h.getActorRole() != null
                                ? h.getActorRole()
                                : resolveActorRoleLabel(h.getChangedByUserId(), historyActors))
                        .remarks(h.getRemarks())
                        .createdAt(h.getCreatedAt())
                        .build())
                .toList();

        List<ComplaintComment> rawComments = isCitizenViewer
                ? commentRepository.findByComplaintIdAndVisibilityOrderByCreatedAtAsc(
                        effective.getId(), CommentVisibility.PUBLIC)
                : commentRepository.findByComplaintIdOrderByCreatedAtAsc(effective.getId());

        List<CommentDto> comments = rawComments.stream()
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

        // Citizens see only citizenVisible attachments; linked reporters see their own child's attachments plus approved AFTER photos
        List<ComplaintAttachment> visibleAttachments;
        if (isCitizenViewer && isLinkedParentViewer) {
            List<ComplaintAttachment> ownChildAtts = attachmentRepository
                    .findByComplaintIdOrderByUploadedAtAsc(viewerChildOfThisParent.get().getId()).stream()
                    .filter(ComplaintAttachment::isCitizenVisible)
                    .toList();
            List<ComplaintAttachment> approvedAfterAtts = attachmentRepository
                    .findByComplaintIdOrderByUploadedAtAsc(effective.getId()).stream()
                    .filter(a -> a.isCitizenVisible() && a.getAttachmentType() == AttachmentType.AFTER)
                    .toList();
            visibleAttachments = new ArrayList<>(ownChildAtts.size() + approvedAfterAtts.size());
            visibleAttachments.addAll(ownChildAtts);
            visibleAttachments.addAll(approvedAfterAtts);
        } else {
            visibleAttachments = attachmentRepository.findByComplaintIdOrderByUploadedAtAsc(complaint.getId()).stream()
                    .filter(a -> !isCitizenViewer || a.isCitizenVisible())
                    .toList();
        }
        List<AttachmentMetadataDto> attachments = visibleAttachments.stream()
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

        List<LinkedReportSummaryDto> linkedReports = buildLinkedReports(complaint, parent, viewer.getId(), isLinkedParentViewer);

        String exposedDescription = isLinkedParentViewer
                ? "Description omitted for reporter privacy."
                : complaint.getDescription();
        String exposedAddress = isLinkedParentViewer ? null : complaint.getAddressText();
        Double exposedLat = isLinkedParentViewer ? null : complaint.getLocation().getY();
        Double exposedLng = isLinkedParentViewer ? null : complaint.getLocation().getX();

        Instant serverNow = clock.instant();
        int effectiveCycle = effective.getSlaCycle() != null ? effective.getSlaCycle() : 1;

        ActorContext actorContext = buildViewerActorContext(viewer, effective, department, isLinkedParentViewer);
        boolean hasAfterPhoto = !isCitizenViewer
                && attachmentRepository.existsByComplaintIdAndAttachmentType(effective.getId(), AttachmentType.AFTER);
        AllowedActionsSummary actions = stateMachine.computeAllowedActions(complaint, effective, actorContext, hasAfterPhoto);

        return ComplaintDetailDto.builder()
                .id(complaint.getId())
                .ticketNo(complaint.getTicketNo())
                .merged(parent != null)
                .parentComplaintId(complaint.getParentComplaintId())
                .parentTicketNo(parent != null ? parent.getTicketNo() : null)
                .citizenId(exposedCitizenId)
                .citizenDisplayName(citizenDisplayName)
                .isAnonymous(complaint.isAnonymous())
                .categoryId(complaint.getCategoryId())
                .categoryName(category != null ? category.getName() : null)
                .departmentId(complaint.getDepartmentId())
                .departmentName(department != null ? department.getName() : null)
                .wardId(complaint.getWardId())
                .wardNumber(ward != null ? ward.getWardNumber() : null)
                .wardName(ward != null ? ward.getName() : null)
                .priority(effective.getPriority())
                .status(isCitizenViewer
                        ? WorkflowNotificationService.projectCitizenStatus(effective.getStatus())
                        : effective.getStatus())
                .escalationLevel(effective.getEscalationLevel())
                .latitude(exposedLat)
                .longitude(exposedLng)
                .accuracyMeters(isLinkedParentViewer ? null : complaint.getAccuracyM())
                .address(exposedAddress)
                .addressSource(complaint.getAddressSource())
                .description(exposedDescription)
                .affectedCount(effective.getAffectedCount())
                .photoLocationMatches(isLinkedParentViewer ? null : complaint.getPhotoLocationMatches())
                .slaWindowSeconds(effective.getSlaWindowSeconds())
                .slaDueAt(effective.getSlaDueAt())
                .slaPausedAt(effective.getSlaPausedAt())
                .pausedDurationSeconds(effective.getPausedDurationSeconds())
                .slaState(slaService.evaluateSlaState(effective, serverNow))
                .slaFraction(slaService.fraction(effective, serverNow))
                .slaCycle(effectiveCycle)
                .firstBreachedAt(effective.getFirstBreachedAt())
                .finalBreachAt(effective.getFinalBreachAt())
                .slaOutcome(effective.getSlaOutcome())
                .createdAt(complaint.getCreatedAt())
                .updatedAt(effective.getUpdatedAt())
                .serverTime(serverNow)
                .timeline(timeline)
                .attachments(attachments)
                .comments(comments)
                .linkedReports(linkedReports)
                .allowedActions(actions.getAllowedActions())
                .blockedReasons(actions.getBlockedReasons())
                .build();
    }

    private ActorContext buildViewerActorContext(UserPrincipal viewer,
                                                 Complaint effectiveRoot,
                                                 Department complaintDept,
                                                 boolean isLinkedParentViewer) {
        if (viewer.getRole() == Role.OFFICER) {
            Officer officer = officerRepository.findByUserId(viewer.getId()).orElse(null);
            String deptName = (officer != null && complaintDept != null && Objects.equals(officer.getDepartmentId(), complaintDept.getId()))
                    ? complaintDept.getName()
                    : (viewer.getDepartmentId() != null
                            ? departmentRepository.findById(viewer.getDepartmentId()).map(Department::getName).orElse(null)
                            : null);
            return ActorContext.builder()
                    .userId(viewer.getId())
                    .role(Role.OFFICER)
                    .officerId(officer != null ? officer.getId() : null)
                    .officerLevel(officer != null ? officer.getLevel() : viewer.getOfficerLevel())
                    .departmentId(officer != null ? officer.getDepartmentId() : viewer.getDepartmentId())
                    .wardId(officer != null ? officer.getWardId() : viewer.getWardId())
                    .departmentName(deptName)
                    .build();
        }
        boolean linked = isLinkedParentViewer
                || (viewer.getRole() == Role.CITIZEN
                && complaintRepository.existsByParentComplaintIdAndCitizenId(effectiveRoot.getId(), viewer.getId()));
        return ActorContext.builder()
                .userId(viewer.getId())
                .role(viewer.getRole())
                .linkedCitizen(linked)
                .build();
    }

    private List<LinkedReportSummaryDto> buildLinkedReports(
            Complaint complaint,
            Complaint parent,
            UUID viewerId,
            boolean isLinkedParentViewer) {
        if (parent != null) {
            return List.of(LinkedReportSummaryDto.builder()
                    .id(parent.getId())
                    .ticketNo(parent.getTicketNo())
                    .ownReport(parent.getCitizenId().equals(viewerId))
                    .createdAt(parent.getCreatedAt())
                    .build());
        }
        List<Complaint> children = complaintRepository.findByParentComplaintIdOrderByCreatedAtAsc(complaint.getId());
        if (isLinkedParentViewer) {
            return children.stream()
                    .filter(child -> child.getCitizenId().equals(viewerId))
                    .map(child -> LinkedReportSummaryDto.builder()
                            .id(child.getId())
                            .ticketNo(child.getTicketNo())
                            .ownReport(true)
                            .createdAt(child.getCreatedAt())
                            .build())
                    .toList();
        }
        return children.stream()
                .map(child -> LinkedReportSummaryDto.builder()
                        .id(child.getId())
                        .ticketNo(child.getTicketNo())
                        .ownReport(child.getCitizenId().equals(viewerId))
                        .createdAt(child.getCreatedAt())
                        .build())
                .toList();
    }

    private Map<UUID, User> loadUsersSafely(Set<UUID> userIds) {
        if (userIds.isEmpty()) {
            return Map.of();
        }
        return userRepository.findAllById(userIds).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));
    }

    private String resolveActorRoleLabel(UUID userId, Map<UUID, User> users) {
        if (userId == null) {
            return "System";
        }
        User u = users.get(userId);
        if (u == null) {
            return "System";
        }
        return switch (u.getRole()) {
            case CITIZEN -> "Citizen";
            case OFFICER -> "Officer";
            case ADMIN -> "Super Admin";
        };
    }

    private int roundToNearest10Meters(Double rawMeters) {
        if (rawMeters == null || !Double.isFinite(rawMeters)) {
            return 0;
        }
        return (int) (Math.round(rawMeters / 10.0) * 10L);
    }
}
