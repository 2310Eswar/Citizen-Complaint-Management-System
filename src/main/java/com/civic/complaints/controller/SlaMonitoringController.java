package com.civic.complaints.controller;

import com.civic.complaints.dto.sla.SlaMonitoringDtos.SchedulerStatusDto;
import com.civic.complaints.dto.sla.SlaMonitoringDtos.SlaSummaryDto;
import com.civic.complaints.service.sla.SlaMonitoringService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@Tag(name = "SLA Monitoring", description = "Scoped officer/supervisor SLA summary and admin scheduler status")
public class SlaMonitoringController {

    private final SlaMonitoringService monitoringService;

    @GetMapping("/api/officer/sla-summary")
    @PreAuthorize("@accessPolicy.isOfficerOrAdmin()")
    @Operation(summary = "Get counts by slaState, escalationLevel, breached highlights, and stale AWAITING_INFO flag within caller scope")
    public SlaSummaryDto getSlaSummary() {
        return monitoringService.getOfficerSlaSummary();
    }

    @GetMapping("/api/admin/scheduler-status")
    @PreAuthorize("@accessPolicy.isAdmin()")
    @Operation(summary = "Get SLA scheduler run telemetry, batch/failure counts, and oldest overdue complaint lag")
    public SchedulerStatusDto getSchedulerStatus() {
        return monitoringService.getAdminSchedulerStatus();
    }
}
