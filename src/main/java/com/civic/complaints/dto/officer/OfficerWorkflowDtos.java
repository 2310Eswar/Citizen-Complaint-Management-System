package com.civic.complaints.dto.officer;

import com.civic.complaints.dto.complaint.CommentDtos.CommentDto;
import com.civic.complaints.dto.complaint.ComplaintDetailDto.AttachmentMetadataDto;
import com.civic.complaints.dto.complaint.ComplaintDetailDto.ComplaintTimelineItemDto;
import com.civic.complaints.entity.AddressSource;
import com.civic.complaints.entity.ComplaintAction;
import com.civic.complaints.entity.ComplaintStatus;
import com.civic.complaints.entity.PriorityLevel;
import com.civic.complaints.entity.SlaOutcome;
import com.civic.complaints.entity.SlaState;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class OfficerWorkflowDtos {

    private OfficerWorkflowDtos() {}

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Optional remarks and version for accepting an assigned complaint")
    public static class AcceptComplaintRequest {
        @Size(max = 1000)
        private String remarks;
        private Integer version;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Request clarification from citizen and pause SLA clock")
    public static class RequestInfoRequest {
        @NotBlank(message = "Clarification message is required")
        @Size(min = 3, max = 1000)
        private String message;
        private Integer version;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Resolve complaint after uploading at least one AFTER photo")
    public static class ResolveComplaintRequest {
        @NotBlank(message = "Resolution remarks are required")
        @Size(min = 3, max = 1000)
        private String remarks;
        private Integer version;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Reject complaint with mandatory justification remarks")
    public static class RejectComplaintRequest {
        @NotBlank(message = "Rejection remarks are required")
        @Size(min = 3, max = 1000)
        private String remarks;
        private Integer version;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Supervisor or Admin reassignment request to an active in-scope officer")
    public static class ReassignComplaintRequest {
        @NotNull(message = "Target officer ID is required")
        private UUID targetOfficerId;

        @NotBlank(message = "Reassignment remarks are required")
        @Size(min = 3, max = 1000)
        private String remarks;

        private Integer version;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Assign unassigned complaint to a same-department active Field Officer (reason required if cross-ward or Commissioner)")
    public static class AssignComplaintRequest {
        @NotNull(message = "Target Field Officer ID is required")
        private UUID targetOfficerId;

        @Size(max = 1000)
        private String reason;

        private Integer version;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Field Officer submits completion report after attaching >=1 AFTER photo")
    public static class CompleteWorkRequest {
        @Size(max = 2000)
        private String completionReport;

        private Integer version;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Field Officer internal flag asking Department Head to request citizen info")
    public static class FlagNeedsInfoRequest {
        @NotBlank(message = "Clarification note for Department Head is required")
        @Size(min = 3, max = 1000)
        private String message;

        private Integer version;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Department Head public update message to citizen without changing complaint status")
    public static class PublishUpdateRequest {
        @NotBlank(message = "Update message is required")
        @Size(min = 3, max = 1000)
        private String message;

        private Integer version;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Ward Head forwards verified field visit work to Department Head")
    public static class ForwardToHeadRequest {
        @NotBlank(message = "Ward review remarks are required")
        @Size(min = 3, max = 1000)
        private String remarks;

        private Integer version;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Department Head approval request promoting completed work to RESOLVED")
    public static class ApproveResolutionRequest {
        @NotBlank(message = "Approval remarks are required")
        @Size(min = 3, max = 1000)
        private String remarks;

        @Schema(description = "Optional subset of AFTER attachment IDs to make visible to citizen; defaults to all AFTER attachments if omitted")
        private List<UUID> visibleAttachmentIds;

        private Integer version;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Department Head internal rework request returning complaint from AWAITING_REVIEW to Field Officer")
    public static class ReturnForReworkRequest {
        @NotBlank(message = "Rework feedback is required")
        @Size(min = 3, max = 1000)
        private String remarks;

        private Integer version;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Officer queue row summary (root complaints only)")
    public static class OfficerQueueItemDto {
        private UUID id;
        private String ticketNo;
        private UUID categoryId;
        private String categoryName;
        private UUID departmentId;
        private String departmentName;
        private UUID wardId;
        private Integer wardNumber;
        private String wardName;
        private PriorityLevel priority;
        private ComplaintStatus status;
        private Integer escalationLevel;
        private Instant slaDueAt;
        private Long slaWindowSeconds;
        private Instant slaPausedAt;
        private boolean slaPaused;
        private SlaState slaState;
        private double slaFraction;
        private int slaCycle;
        private Integer affectedCount;
        private long attachmentCount;
        private UUID assignedOfficerId;
        private String assignedOfficerName;
        private UUID wardHeadId;
        private String wardHeadName;
        private UUID escalationHandlerId;
        private boolean unassignedQueue;
        private boolean needsReassignment;
        private Instant createdAt;
        private Instant serverTime;
        private List<ComplaintAction> allowedActions;
        private Map<ComplaintAction, String> blockedReasons;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Officer / Admin complaint detail with role-enforced privacy masking")
    public static class OfficerComplaintDetailDto {
        private UUID id;
        private String ticketNo;
        private UUID categoryId;
        private String categoryName;
        private UUID departmentId;
        private String departmentName;
        private UUID wardId;
        private Integer wardNumber;
        private String wardName;
        private PriorityLevel priority;
        private ComplaintStatus status;
        private ComplaintStatus previousStatus;
        private ComplaintStatus statusBeforeEscalation;
        private Integer escalationLevel;
        private Double latitude;
        private Double longitude;
        private Double accuracyMeters;
        private String address;
        private AddressSource addressSource;
        private String description;
        private String completionReport;
        private String wardReviewNote;
        private boolean isAnonymous;
        private Integer affectedCount;
        private Boolean photoLocationMatches;
        private UUID wardHeadId;
        private String wardHeadName;
        private String wardHeadDesignation;
        private UUID assignedOfficerId;
        private String assignedOfficerName;
        private String assignedOfficerDesignation;
        private Instant assignedAt;
        private UUID escalationHandlerId;
        private String escalationHandlerDesignation;
        private boolean unassignedQueue;
        private boolean needsReassignment;
        private Long slaWindowSeconds;
        private Instant slaDueAt;
        private Instant slaPausedAt;
        private Long pausedDurationSeconds;
        private SlaState slaState;
        private double slaFraction;
        private int slaCycle;
        private Instant firstBreachedAt;
        private Instant finalBreachAt;
        private SlaOutcome slaOutcome;
        private boolean publicSlaFlagged;
        private Instant resolvedAt;
        private Instant closedAt;
        private Integer version;
        private Instant createdAt;
        private Instant updatedAt;
        private Instant serverTime;
        private String citizenDisplayName;
        private String citizenEmailMasked;
        private String citizenMobileMasked;
        private long linkedChildCount;
        private List<ComplaintTimelineItemDto> timeline;
        private List<AttachmentMetadataDto> attachments;
        private List<CommentDto> comments;
        private List<ComplaintAction> allowedActions;
        private Map<ComplaintAction, String> blockedReasons;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Scoped queue counts by status and SLA urgency bucket for dashboard badges")
    public static class DashboardSummaryDto {
        private long totalOpen;
        private long assignedToMe;
        private long escalatedToMe;
        private long unassignedQueue;
        private Map<ComplaintStatus, Long> byStatus;
        private Map<String, Long> bySlaUrgency;
        private Map<SlaState, Long> bySlaState;
        private Instant serverTime;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Eligible active Level 0 Field Officer candidate for assignment/reassignment (no contact PII)")
    public static class ReassignmentCandidateDto {
        private UUID id;
        private String displayName;
        private Integer level;
        private String designation;
        private UUID wardId;
        private String wardName;
        private Integer wardNumber;
        private boolean wardMatch;
        private boolean suggested;
        private long openComplaintCount;
    }
}
