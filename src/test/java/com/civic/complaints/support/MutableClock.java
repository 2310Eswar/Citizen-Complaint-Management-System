package com.civic.complaints.support;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Thread-safe controllable Clock for deterministic SLA unit and integration tests.
 */
public class MutableClock extends Clock {

    private final AtomicReference<Instant> current;
    private final ZoneId zone;

    public MutableClock(Instant initialInstant, ZoneId zone) {
        this.current = new AtomicReference<>(Objects.requireNonNull(initialInstant));
        this.zone = Objects.requireNonNull(zone);
    }

    public static MutableClock utc(Instant initialInstant) {
        return new MutableClock(initialInstant, ZoneId.of("UTC"));
    }

    public void setInstant(Instant instant) {
        current.set(Objects.requireNonNull(instant));
    }

    public void advance(Duration duration) {
        Objects.requireNonNull(duration);
        current.updateAndGet(now -> now.plus(duration));
    }

    @Override
    public ZoneId getZone() {
        return zone;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        return new MutableClock(current.get(), zone) {
            @Override
            public Instant instant() {
                return MutableClock.this.instant();
            }
        };
    }

    @Override
    public Instant instant() {
        return current.get();
    }
}
