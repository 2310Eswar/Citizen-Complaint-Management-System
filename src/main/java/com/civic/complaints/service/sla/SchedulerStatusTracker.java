package com.civic.complaints.service.sla;

import lombok.Getter;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

@Component
@Getter
public class SchedulerStatusTracker {

    private final AtomicReference<Instant> lastRunAt = new AtomicReference<>();
    private final AtomicReference<Instant> lastCompletedAt = new AtomicReference<>();
    private final AtomicLong lastBatchChecked = new AtomicLong(0);
    private final AtomicLong lastWarnings75Sent = new AtomicLong(0);
    private final AtomicLong lastWarnings90Sent = new AtomicLong(0);
    private final AtomicLong lastEscalationsProcessed = new AtomicLong(0);
    private final AtomicLong lastFinalBreaches = new AtomicLong(0);
    private final AtomicLong lastFailureCount = new AtomicLong(0);
    private final AtomicLong totalFailures = new AtomicLong(0);
    private final AtomicReference<String> lastErrorMessage = new AtomicReference<>();

    public void recordRun(Instant startedAt,
                          Instant finishedAt,
                          long batchChecked,
                          long warn75,
                          long warn90,
                          long escalations,
                          long finalBreaches,
                          long failures,
                          String errorSummary) {
        lastRunAt.set(startedAt);
        lastCompletedAt.set(finishedAt);
        lastBatchChecked.set(batchChecked);
        lastWarnings75Sent.set(warn75);
        lastWarnings90Sent.set(warn90);
        lastEscalationsProcessed.set(escalations);
        lastFinalBreaches.set(finalBreaches);
        lastFailureCount.set(failures);
        if (failures > 0) {
            totalFailures.addAndGet(failures);
            lastErrorMessage.set(errorSummary);
        } else {
            lastErrorMessage.set(null);
        }
    }
}
