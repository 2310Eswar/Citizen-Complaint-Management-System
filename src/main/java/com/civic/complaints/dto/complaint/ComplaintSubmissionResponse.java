package com.civic.complaints.dto.complaint;

import com.civic.complaints.entity.ComplaintStatus;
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
@Schema(description = "Response returned after creating or idempotently replaying a complaint submission")
public class ComplaintSubmissionResponse {

    @Schema(description = "Complaint UUID")
    private UUID id;

    @Schema(description = "Unique human-readable ticket number", example = "CMP-2026-000001")
    private String ticketNo;

    @Schema(description = "Effective complaint status (reads parent status when merged)")
    private ComplaintStatus status;

    @Schema(description = "True when this submission matched and linked to an existing open complaint within 50 m")
    private boolean merged;

    @Schema(description = "Parent ticket number when merged is true")
    private String parentTicketNo;

    @Schema(description = "Assigned municipal ward name (or Unassigned for Ward 99 fallback)")
    private String wardName;

    @Schema(description = "Routed municipal department name")
    private String departmentName;

    @Schema(description = "Normalized street/locality address")
    private String address;

    @Schema(description = "Total citizen impact count on the root ticket")
    private Integer affectedCount;

    @Schema(description = "Calculated SLA resolution deadline timestamp (UTC ISO-8601)")
    private Instant slaDueAt;

    @Schema(description = "Submission timestamp (UTC ISO-8601)")
    private Instant createdAt;

    @Schema(description = "Authoritative server clock timestamp for client drift correction")
    private Instant serverTime;
}
