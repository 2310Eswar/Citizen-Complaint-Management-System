package com.civic.complaints.dto.auth;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class RegisterRequest {

    @NotBlank(message = "Full name is required")
    @Size(min = 2, max = 150, message = "Full name must be between 2 and 150 characters")
    private String fullName;

    @Email(message = "Invalid email format")
    @Size(max = 150)
    private String email;

    @Pattern(regexp = "^\\+?[1-9]\\d{7,14}$", message = "Invalid mobile number format")
    private String mobile;

    @NotBlank(message = "Password is required")
    @Size(min = 10, max = 128, message = "Password must be at least 10 characters")
    private String password;

    @Pattern(regexp = "^(en|ta)$", message = "Preferred language must be 'en' or 'ta'")
    private String preferredLanguage;
}
