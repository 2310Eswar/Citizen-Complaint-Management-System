package com.civic.complaints.dto.admin;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import lombok.Builder;
import lombok.Data;

import java.time.Instant;
import java.util.UUID;

public final class OfficerAdminDtos {

    private OfficerAdminDtos() {}

    @Data
    @Builder
    @Schema(description = "Admin view of a municipal officer account")
    public static class OfficerAdminDto {
        private UUID id;
        private UUID userId;
        private String fullName;
        private String email;
        private String mobile;
        private UUID departmentId;
        private String departmentName;
        private UUID wardId;
        private String wardName;
        private Integer wardNumber;
        private Integer level;
        private String designation;
        private boolean isActive;
        private boolean mustChangePassword;
        private Integer version;
        private Instant createdAt;
        private Instant updatedAt;
    }

    @Data
    @Schema(description = "Update officer assignment, level, or designation")
    public static class UpdateOfficerRequest {
        @NotNull(message = "Department ID is required")
        private UUID departmentId;

        private UUID wardId;

        @NotNull(message = "Level is required")
        @Min(value = 0, message = "Officer level must be between 0 and 3")
        @Max(value = 3, message = "Officer level must be between 0 and 3")
        private Integer level;

        @NotBlank(message = "Designation is required")
        @Size(min = 2, max = 100)
        private String designation;

        @NotNull(message = "Version is required for optimistic locking")
        private Integer version;

        @Schema(hidden = true)
        @JsonProperty(value = "role", access = JsonProperty.Access.WRITE_ONLY)
        private String requestedRole;
    }

    @Data
    @Schema(description = "Admin password reset payload (triggers forced change on next login)")
    public static class ResetOfficerPasswordRequest {
        @NotBlank(message = "Temporary password is required")
        @Size(min = 10, max = 128, message = "Temporary password must be at least 10 characters")
        private String temporaryPassword;

        @NotNull(message = "Version is required for optimistic locking")
        private Integer version;

        @Schema(hidden = true)
        @JsonProperty(value = "role", access = JsonProperty.Access.WRITE_ONLY)
        private String requestedRole;
    }
}
