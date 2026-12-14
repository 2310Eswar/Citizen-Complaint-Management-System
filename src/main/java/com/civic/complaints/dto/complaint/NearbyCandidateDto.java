package com.civic.complaints.dto.complaint;

import com.civic.complaints.entity.ComplaintStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "Privacy-safe open nearby complaint candidate within duplicate search radius")
public class NearbyCandidateDto {

    @Schema(description = "Root ticket number", example = "CMP-2026-000001")
    private String ticketNo;

    @Schema(description = "Complaint category display name")
    private String category;

    @Schema(description = "Current status of the root complaint")
    private ComplaintStatus status;

    @Schema(description = "Number of linked citizen reports")
    private Integer affectedCount;

    @Schema(description = "Approximate distance rounded to the nearest 10 meters", example = "30")
    private Integer distanceMeters;
}
