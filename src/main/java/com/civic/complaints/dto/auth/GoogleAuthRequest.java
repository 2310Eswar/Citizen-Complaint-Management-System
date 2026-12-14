package com.civic.complaints.dto.auth;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

@Data
@Schema(description = "Google Identity Services ID token sign-in/sign-up payload")
public class GoogleAuthRequest {

    @NotBlank(message = "Google ID token is required")
    private String idToken;

    @Pattern(regexp = "^(en|ta)$", message = "Preferred language must be 'en' or 'ta'")
    private String preferredLanguage;
}
