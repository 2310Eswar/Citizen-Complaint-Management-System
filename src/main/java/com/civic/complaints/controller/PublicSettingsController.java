package com.civic.complaints.controller;

import com.civic.complaints.dto.admin.SystemAdminDtos.PublicSettingsDto;
import com.civic.complaints.service.admin.SystemSettingAdminService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/public/settings")
@RequiredArgsConstructor
@Tag(name = "Public Settings", description = "Public non-sensitive system configuration flags")
public class PublicSettingsController {

    private final SystemSettingAdminService settingAdminService;

    @GetMapping
    @Operation(summary = "Expose demoTimingActive flag only (no internal settings or secrets)")
    public ResponseEntity<PublicSettingsDto> getPublicSettings() {
        return ResponseEntity.ok(settingAdminService.getPublicSettings());
    }
}
