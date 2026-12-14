package com.civic.complaints.dto.auth;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import lombok.Data;

import java.util.UUID;

@Data
public class CreateOfficerRequest {

    @Schema(hidden = true)
    @JsonProperty(value = "role", access = JsonProperty.Access.WRITE_ONLY)
    private String requestedRole;

    @NotBlank(message = "Full name is required")
    @Size(min = 2, max = 150)
    private String fullName;

    @NotBlank(message = "Email is required")
    @Email(message = "Invalid email format")
    @Size(max = 150)
    private String email;

    @NotBlank(message = "Mobile number is required")
    @Pattern(regexp = "^\\+?[1-9]\\d{7,14}$", message = "Invalid mobile number format")
    private String mobile;

    @NotBlank(message = "Temporary password is required")
    @Size(min = 10, max = 128, message = "Password must be at least 10 characters")
    private String temporaryPassword;

    @NotNull(message = "Department ID is required")
    private UUID departmentId;

    private UUID wardId;

    @NotNull(message = "Officer level is required")
    @Min(0)
    @Max(3)
    private Integer level;

    @NotBlank(message = "Designation is required")
    @Size(max = 100)
    private String designation;
}
