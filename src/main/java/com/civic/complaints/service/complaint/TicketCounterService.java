package com.civic.complaints.service.complaint;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Locale;

/**
 * Generates sequential annual ticket numbers (CMP-YYYY-NNNNNN) using a single atomic PostgreSQL
 * upsert so row locks are held for the shortest possible duration late in a transaction.
 */
@Service
public class TicketCounterService {

    private static final String ATOMIC_INCREMENT_SQL = """
            INSERT INTO ticket_counters (year, current_val)
            VALUES (?, 1)
            ON CONFLICT (year) DO UPDATE
                SET current_val = ticket_counters.current_val + 1
            RETURNING current_val
            """;

    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;
    private final ZoneId zoneId;

    public TicketCounterService(
            JdbcTemplate jdbcTemplate,
            Clock clock,
            @Value("${app.complaints.timezone:Asia/Kolkata}") String timezone) {
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
        this.zoneId = ZoneId.of(timezone);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public String nextTicketNumber() {
        int year = ZonedDateTime.now(clock.withZone(zoneId)).getYear();
        Long nextVal = jdbcTemplate.queryForObject(ATOMIC_INCREMENT_SQL, Long.class, year);
        if (nextVal == null) {
            throw new IllegalStateException("Failed to allocate ticket number for year " + year);
        }
        return String.format(Locale.ROOT, "CMP-%04d-%06d", year, nextVal);
    }
}
