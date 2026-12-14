package com.civic.complaints.dto.admin;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Builder;
import lombok.Data;

import java.time.Instant;
import java.util.UUID;

public final class DepartmentDtos {

    private DepartmentDtos() {}

    @Data
    @Builder
    @Schema(description = "Department master record")
    public static class DepartmentDto {
        private UUID id;
        private String name;
        private String code;
        private UUID headOfficerId;
        private String headOfficerName;
        private String contactEmail;
        private boolean isActive;
        private Integer version;
        private Instant createdAt;
        private Instant updatedAt;
    }

    @Data
    @Schema(description = "Create department payload")
    public static class CreateDepartmentRequest {
        @NotBlank(message = "Department name is required")
        @Size(min = 2, max = 120, message = "Department name must be between 2 and 120 characters")
        private String name;

        @NotBlank(message = "Department code is required")
        @Size(min = 2, max = 20, message = "Department code must be between 2 and 20 characters")
        @Pattern(regexp = "^[A-Za-z0-9_-]+$", message = "Code must be alphanumeric with optional '-' or '_'")
        private String code;

        @Email(message = "Invalid contact email")
        @Size(max = 150)
        private String contactEmail;
    }

    @Data
    @Schema(description = "Update department payload (supports assigning an active Level 2 head officer)")
    public static class UpdateDepartmentRequest {
        @NotBlank(message = "Department name is required")
        @Size(min = 2, max = 120, message = "Department name must be between 2 and 120 characters")
        private String name;

        @NotBlank(message = "Department code is required")
        @Size(min = 2, max = 20, message = "Department code must be between 2 and 20 characters")
        @Pattern(regexp = "^[A-Za-z0-9_-]+$", message = "Code must be alphanumeric with optional '-' or '_'")
        private String code;

        @Email(message = "Invalid contact email")
        @Size(max = 150)
        private String contactEmail;

        private UUID headOfficerId;

        @NotNull(message = "Version is required for optimistic locking")
        private Integer version;
    }

    @Data
    @Schema(description = "Atomically replace a department's active Level 2 Department Head")
    public static class ReplaceDepartmentHeadRequest {
        @NotNull(message = "Replacement head officer ID is required")
        private UUID newHeadOfficerId;

        @NotNull(message = "Version is required for optimistic locking")
        private Integer version;

        @Size(max = 500, message = "Reason cannot exceed 500 characters")
        private String reason;
    }
}
