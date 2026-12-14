package com.civic.complaints.dto.complaint;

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
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "Paginated summary view of a citizen's complaint")
public class ComplaintSummaryDto {
    private UUID id;
    private String ticketNo;
    private boolean merged;
    private UUID parentComplaintId;
    private String parentTicketNo;
    private UUID categoryId;
    private String categoryName;
    private UUID departmentId;
    private String departmentName;
    private UUID wardId;
    private String wardName;
    private ComplaintStatus status;
    private PriorityLevel priority;
    private Integer escalationLevel;
    private Integer affectedCount;
    private Instant slaDueAt;
    private Long slaWindowSeconds;
    private SlaState slaState;
    private double slaFraction;
    private int slaCycle;
    private SlaOutcome slaOutcome;
    private Boolean photoLocationMatches;
    private boolean isAnonymous;
    private long attachmentCount;
    private UUID thumbnailAttachmentId;
    private Instant createdAt;
    private Instant updatedAt;
    private Instant serverTime;
}
