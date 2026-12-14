package com.civic.complaints.dto.auth;

import com.civic.complaints.entity.OtpPurpose;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
public class ResendOtpRequest {

    @NotBlank(message = "Identifier (email or mobile) is required")
    private String identifier;

    private OtpPurpose purpose = OtpPurpose.SIGNUP;
}
