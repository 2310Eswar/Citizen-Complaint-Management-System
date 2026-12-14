package com.civic.complaints.dto.sla;

import com.civic.complaints.entity.SlaState;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.Map;

public final class SlaMonitoringDtos {

    private SlaMonitoringDtos() {}

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Scoped SLA health breakdown by state and escalation level")
    public static class SlaSummaryDto {
        private long totalOpen;
        private long breachedCount;
        private long finalBreachCount;
        private long staleAwaitingInfoCount;
        private Map<SlaState, Long> bySlaState;
        private Map<Integer, Long> byEscalationLevel;
        private Instant serverTime;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Admin SLA scheduler runtime telemetry and overdue lag")
    public static class SchedulerStatusDto {
        private Instant lastRunAt;
        private Instant lastCompletedAt;
        private long lastBatchChecked;
        private long lastWarnings75Sent;
        private long lastWarnings90Sent;
        private long lastEscalationsProcessed;
        private long lastFinalBreaches;
        private long lastFailureCount;
        private long totalFailures;
        private String lastErrorMessage;
        private long overdueCount;
        private Long oldestOverdueAgeSeconds;
        private Instant serverTime;
    }
}
