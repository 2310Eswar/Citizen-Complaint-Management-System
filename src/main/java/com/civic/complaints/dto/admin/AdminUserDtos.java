package com.civic.complaints.dto.admin;

import com.civic.complaints.entity.Role;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public final class AdminUserDtos {

    private AdminUserDtos() {}

    public enum UserAccountStatus {
        ACTIVE,
        SUSPENDED,
        RESTRICTED,
        ANONYMIZED
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Paginated super-admin view of any user with masked contact details")
    public static class AdminUserSummaryDto {
        private UUID id;
        private String fullName;
        private String maskedEmail;
        private String maskedMobile;
        private Role role;
        private UserAccountStatus status;
        private boolean active;
        private boolean postingRestricted;
        private boolean mustChangePassword;
        private Instant createdAt;
        private Instant lastLoginAt;
        private Integer version;

        // Officer metadata (present when role == OFFICER)
        private UUID officerId;
        private Integer level;
        private UUID departmentId;
        private String departmentName;
        private UUID wardId;
        private Integer wardNumber;
        private String wardName;
        private String designation;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Detailed user profile for super admin (contacts masked; aggregate complaint counts only)")
    public static class AdminUserDetailDto {
        private UUID id;
        private String fullName;
        private String maskedEmail;
        private String maskedMobile;
        private Role role;
        private UserAccountStatus status;
        private boolean active;
        private boolean postingRestricted;
        private String restrictionReason;
        private Instant restrictedAt;
        private String suspensionReason;
        private Instant suspendedAt;
        private Instant anonymizedAt;
        private boolean mustChangePassword;
        private String preferredLanguage;
        private Instant createdAt;
        private Instant updatedAt;
        private Instant lastLoginAt;
        private Integer version;

        private UUID officerId;
        private Integer level;
        private UUID departmentId;
        private String departmentName;
        private UUID wardId;
        private Integer wardNumber;
        private String wardName;
        private String designation;

        @Schema(description = "Aggregate complaint counts grouped by status (no identifying complaint links or anonymous flags)")
        private Map<String, Long> complaintCountsByStatus;
        private long totalComplaints;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Unmasked contact details returned only via explicit audited reveal-contact action")
    public static class RevealedContactDto {
        private UUID userId;
        private String email;
        private String mobile;
        private Instant revealedAt;
    }

    @Data
    @Schema(description = "Optimistic-locked action requiring a mandatory audit reason")
    public static class ReasonedUserActionRequest {
        @NotBlank(message = "Reason is required")
        @Size(min = 5, max = 500, message = "Reason must be between 5 and 500 characters")
        private String reason;

        @NotNull(message = "Version is required for optimistic locking")
        private Integer version;

        @Schema(hidden = true)
        @JsonProperty(value = "role", access = JsonProperty.Access.WRITE_ONLY)
        private String requestedRole;
    }

    @Data
    @Schema(description = "Optimistic-locked action with optional audit reason")
    public static class VersionedUserActionRequest {
        @Size(max = 500, message = "Reason must not exceed 500 characters")
        private String reason;

        @NotNull(message = "Version is required for optimistic locking")
        private Integer version;

        @Schema(hidden = true)
        @JsonProperty(value = "role", access = JsonProperty.Access.WRITE_ONLY)
        private String requestedRole;
    }

    @Data
    @Schema(description = "Irreversible anonymization request requiring confirmation phrase ANONYMIZE")
    public static class AnonymizeUserRequest {
        @NotBlank(message = "Confirmation phrase is required")
        @Size(max = 64)
        private String confirmationPhrase;

        @Size(max = 500, message = "Reason must not exceed 500 characters")
        private String reason;

        @NotNull(message = "Version is required for optimistic locking")
        private Integer version;

        @Schema(hidden = true)
        @JsonProperty(value = "role", access = JsonProperty.Access.WRITE_ONLY)
        private String requestedRole;
    }
}
