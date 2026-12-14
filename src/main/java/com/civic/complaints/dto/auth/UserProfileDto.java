package com.civic.complaints.dto.auth;

import com.civic.complaints.entity.Role;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class UserProfileDto {
    private UUID id;
    private String fullName;
    private String email;
    private String mobile;
    private Role role;
    private boolean mustChangePassword;
    private Integer level;
    private UUID officerId;
    private UUID departmentId;
    private String departmentName;
    private UUID wardId;
    private Integer wardNumber;
    private String wardName;
    private String designation;
    private String preferredLanguage;
    private Map<String, Boolean> notificationPreferences;
    private Instant createdAt;
}
