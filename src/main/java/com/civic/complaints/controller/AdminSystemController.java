package com.civic.complaints.controller;

import com.civic.complaints.dto.admin.PageResponse;
import com.civic.complaints.dto.admin.SystemAdminDtos.*;
import com.civic.complaints.service.admin.AdminAuditService;
import com.civic.complaints.service.admin.SystemSettingAdminService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.UUID;

@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
@PreAuthorize("@accessPolicy.canManageMasterData()")
@Tag(name = "Admin System & Audit", description = "Dynamic SLA time scale settings and immutable admin audit logs")
public class AdminSystemController {

    private final SystemSettingAdminService settingAdminService;
    private final AdminAuditService auditService;

    @GetMapping("/settings/sla-scale")
    @Operation(summary = "Get dynamic sla_time_scale setting")
    public ResponseEntity<SlaScaleSettingDto> getSlaScale() {
        return ResponseEntity.ok(settingAdminService.getSlaScaleSetting());
    }

    @PutMapping("/settings/sla-scale")
    @Operation(summary = "Update dynamic sla_time_scale without server restart")
    public ResponseEntity<SlaScaleSettingDto> updateSlaScale(@Valid @RequestBody UpdateSlaScaleRequest request) {
        return ResponseEntity.ok(settingAdminService.updateSlaScale(request));
    }

    @GetMapping("/audit-log")
    @Operation(summary = "Search admin audit logs with filters and capped pagination")
    public ResponseEntity<PageResponse<AdminAuditLogDto>> listAuditLogs(
            @RequestParam(required = false) UUID actorUserId,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String entityType,
            @RequestParam(required = false) UUID entityId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "createdAt") String sortBy,
            @RequestParam(defaultValue = "desc") String direction) {
        return ResponseEntity.ok(auditService.search(
                actorUserId, action, entityType, entityId, from, to, page, size, sortBy, direction));
    }
}
