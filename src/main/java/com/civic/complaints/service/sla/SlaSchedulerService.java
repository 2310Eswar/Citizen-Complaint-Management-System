package com.civic.complaints.service.sla;

import lombok.RequiredArgsConstructor;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Distributed ShedLock-guarded SLA tick runner.
 * Interval defaults to 60 s; lockAtLeastFor (10 s) < interval < lockAtMostFor (4 m).
 */
@Component
@ConditionalOnProperty(value = "app.sla.scheduler-enabled", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
public class SlaSchedulerService {

    private final SlaEngineService slaEngineService;

    @Scheduled(fixedDelayString = "${app.sla.check-rate-ms:60000}")
    @SchedulerLock(name = "slaEngineTick", lockAtMostFor = "PT4M", lockAtLeastFor = "PT10S")
    public void scheduledTick() {
        slaEngineService.runTick();
    }
}
