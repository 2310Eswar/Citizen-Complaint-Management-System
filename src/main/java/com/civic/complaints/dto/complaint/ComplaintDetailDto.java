package com.civic.complaints.dto.complaint;

import com.civic.complaints.dto.complaint.CommentDtos.CommentDto;
import com.civic.complaints.entity.AddressSource;
import com.civic.complaints.entity.AttachmentType;
import com.civic.complaints.entity.ComplaintAction;
import com.civic.complaints.entity.ComplaintStatus;
import com.civic.complaints.entity.PriorityLevel;
import com.civic.complaints.entity.SlaOutcome;
import com.civic.complaints.entity.SlaState;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "Detailed complaint view with parent-resolved status/SLA, timeline, and attachments")
public class ComplaintDetailDto {
    private UUID id;
    private String ticketNo;
    private boolean merged;
    private UUID parentComplaintId;
    private String parentTicketNo;
    private UUID citizenId;
    private String citizenDisplayName;
    private boolean isAnonymous;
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
    private Double latitude;
    private Double longitude;
    private Double accuracyMeters;
    private String address;
    private AddressSource addressSource;
    private String description;
    private Integer affectedCount;
    private Boolean photoLocationMatches;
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
    private Instant createdAt;
    private Instant updatedAt;
    private Instant serverTime;
    private List<ComplaintTimelineItemDto> timeline;
    private List<AttachmentMetadataDto> attachments;
    private List<CommentDto> comments;
    private List<LinkedReportSummaryDto> linkedReports;
    private List<ComplaintAction> allowedActions;
    private Map<ComplaintAction, String> blockedReasons;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ComplaintTimelineItemDto {
        private UUID id;
        private ComplaintStatus fromStatus;
        private ComplaintStatus toStatus;
        private String actorRoleLabel;
        private String remarks;
        private Instant createdAt;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class AttachmentMetadataDto {
        private UUID id;
        private UUID complaintId;
        private AttachmentType attachmentType;
        private String mimeType;
        private Long fileSize;
        private Integer width;
        private Integer height;
        private String sha256;
        private boolean magicVerified;
        private boolean citizenVisible;
        private Boolean photoLocationMatches;
        private Instant uploadedAt;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class LinkedReportSummaryDto {
        private UUID id;
        private String ticketNo;
        private boolean ownReport;
        private Instant createdAt;
    }
}
