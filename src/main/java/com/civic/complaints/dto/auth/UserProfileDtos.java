package com.civic.complaints.dto.auth;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public final class UserProfileDtos {

    private UserProfileDtos() {}

    @Data
    @Schema(description = "Update current user's name, language, and notification preferences")
    public static class UpdateProfileRequest {
        @Size(min = 2, max = 150, message = "Full name must be between 2 and 150 characters")
        private String fullName;

        @Pattern(regexp = "^(en|ta)$", message = "Preferred language must be 'en' or 'ta'")
        private String preferredLanguage;

        @Schema(description = "Boolean notification toggles (allowed keys: emailUpdates, slaAlerts)")
        private Map<String, Boolean> notificationPreferences;
    }

    public enum ContactChannel {
        EMAIL,
        MOBILE
    }

    @Data
    @Schema(description = "Request an OTP to verify changing email or mobile number")
    public static class RequestContactChangeRequest {
        @NotNull(message = "Channel is required (EMAIL or MOBILE)")
        private ContactChannel channel;

        @NotBlank(message = "New contact value is required")
        @Size(max = 150)
        private String newContact;
    }

    @Data
    @Schema(description = "Verify OTP to apply pending email or mobile change")
    public static class VerifyContactChangeRequest {
        @NotNull(message = "Channel is required (EMAIL or MOBILE)")
        private ContactChannel channel;

        @NotBlank(message = "New contact value is required")
        @Size(max = 150)
        private String newContact;

        @NotBlank(message = "OTP is required")
        @Pattern(regexp = "^\\d{6}$", message = "OTP must be 6 digits")
        private String otp;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Active refresh session metadata (no secret tokens exposed)")
    public static class UserSessionDto {
        private UUID familyId;
        private Instant createdAt;
        private Instant expiresAt;
        private boolean current;
    }
}
