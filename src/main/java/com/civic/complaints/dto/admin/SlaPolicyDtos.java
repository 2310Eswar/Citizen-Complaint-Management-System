package com.civic.complaints.dto.admin;

import com.civic.complaints.entity.PriorityLevel;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.Data;

import java.time.Instant;
import java.util.UUID;

public final class SlaPolicyDtos {

    private SlaPolicyDtos() {}

    @Data
    @Builder
    @Schema(description = "SLA policy for a category and priority tier")
    public static class SlaPolicyDto {
        private UUID id;
        private UUID categoryId;
        private String categoryName;
        private PriorityLevel priority;
        private Integer resolutionHours;
        private Integer escalationHours;
        private Integer version;
        private Instant updatedAt;
    }

    @Data
    @Schema(description = "Update SLA policy payload (affects future SLA windows only)")
    public static class UpdateSlaPolicyRequest {
        @NotNull(message = "Resolution hours is required")
        @Min(value = 1, message = "Resolution hours must be greater than 0")
        private Integer resolutionHours;

        @NotNull(message = "Escalation hours is required")
        @Min(value = 1, message = "Escalation hours must be greater than 0")
        private Integer escalationHours;

        @NotNull(message = "Version is required for optimistic locking")
        private Integer version;
    }
}
