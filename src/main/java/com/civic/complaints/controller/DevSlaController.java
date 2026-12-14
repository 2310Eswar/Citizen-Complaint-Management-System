package com.civic.complaints.controller;

import com.civic.complaints.service.sla.SlaEngineService;
import com.civic.complaints.service.sla.SlaEngineService.TickResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/admin/dev/sla")
@Profile("dev")
@RequiredArgsConstructor
@Tag(name = "Developer SLA Helpers", description = "Non-production endpoint for manually triggering one SLA tick during demos/tests")
public class DevSlaController {

    private final SlaEngineService slaEngineService;
    private final Clock clock;

    @PostMapping("/run-now")
    @PreAuthorize("@accessPolicy.isAdmin()")
    @Operation(summary = "Execute one SLA threshold/escalation tick immediately (dev profile only)")
    public Map<String, Object> runNow() {
        TickResult res = slaEngineService.runTick();
        Instant now = clock.instant();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("startedAt", res.startedAt());
        out.put("completedAt", res.completedAt());
        out.put("batchChecked", res.batchChecked());
        out.put("warnings75Sent", res.warnings75Sent());
        out.put("warnings90Sent", res.warnings90Sent());
        out.put("escalationsProcessed", res.escalationsProcessed());
        out.put("finalBreaches", res.finalBreaches());
        out.put("failures", res.failures());
        out.put("serverTime", now);
        return out;
    }
}
