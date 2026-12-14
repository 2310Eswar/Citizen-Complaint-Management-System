package com.civic.complaints.service.complaint;

import com.civic.complaints.entity.PriorityLevel;
import com.civic.complaints.repository.SlaPolicyRepository;
import com.civic.complaints.service.admin.SystemSettingAdminService;
import com.civic.complaints.service.sla.SlaService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@Testcontainers
class TicketCounterAndSlaTest {

    @Container
    static PostgreSQLContainer<?> postgis = new PostgreSQLContainer<>(
            DockerImageName.parse("postgis/postgis:16-3.4").asCompatibleSubstituteFor("postgres")
    );

    @DynamicPropertySource
    static void configureProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgis::getJdbcUrl);
        registry.add("spring.datasource.username", postgis::getUsername);
        registry.add("spring.datasource.password", postgis::getPassword);
    }

    @Autowired private TicketCounterService ticketCounterService;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private TransactionTemplate transactionTemplate;
    @Autowired private SlaPolicyRepository slaPolicyRepository;
    @Autowired private SystemSettingAdminService systemSettingAdminService;

    @Test
    @DisplayName("50 parallel ticket allocations produce unique sequential numbers with zero gaps or collisions")
    void concurrent50TicketNumbersAreUniqueAndSequential() throws Exception {
        Long baseline = jdbcTemplate.queryForObject(
                "SELECT COALESCE((SELECT current_val FROM ticket_counters WHERE year = 2026), 0)", Long.class);
        long start = baseline != null ? baseline : 0L;

        int threads = 50;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<String>> futures = new ArrayList<>();

        Clock fixed2026Clock = Clock.fixed(Instant.parse("2026-06-15T10:00:00Z"), ZoneOffset.UTC);
        TicketCounterService fixedYearService = new TicketCounterService(jdbcTemplate, fixed2026Clock, "Asia/Kolkata");

        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                go.await();
                return transactionTemplate.execute(status -> fixedYearService.nextTicketNumber());
            }));
        }

        assertTrue(ready.await(15, TimeUnit.SECONDS));
        go.countDown();

        List<String> tickets = new ArrayList<>();
        for (Future<String> f : futures) {
            tickets.add(f.get(20, TimeUnit.SECONDS));
        }
        pool.shutdown();

        Set<String> unique = new HashSet<>(tickets);
        assertEquals(threads, unique.size(), "All 50 generated ticket numbers must be unique");

        List<Long> seqNums = tickets.stream()
                .map(t -> Long.parseLong(t.substring("CMP-2026-".length())))
                .sorted()
                .toList();

        for (int i = 0; i < threads; i++) {
            assertEquals(start + 1 + i, seqNums.get(i));
        }
    }

    @Test
    @DisplayName("Ticket year rolls over strictly at midnight Asia/Kolkata using injected Clock (not UTC)")
    void istMidnightRolloverUsesConfiguredClockNotUtc() {
        // 18:29:59 UTC == 23:59:59 IST on 2026-12-31 -> still year 2026
        Clock beforeMidnightIst = Clock.fixed(Instant.parse("2026-12-31T18:29:59Z"), ZoneOffset.UTC);
        TicketCounterService beforeService = new TicketCounterService(jdbcTemplate, beforeMidnightIst, "Asia/Kolkata");
        String beforeTicket = transactionTemplate.execute(s -> beforeService.nextTicketNumber());
        assertNotNull(beforeTicket);
        assertTrue(beforeTicket.startsWith("CMP-2026-"), "Expected 2026 before IST midnight, got " + beforeTicket);

        // 18:30:01 UTC == 00:00:01 IST on 2027-01-01 (still Dec 31 in UTC!) -> rolls over to 2027
        Clock afterMidnightIst = Clock.fixed(Instant.parse("2026-12-31T18:30:01Z"), ZoneOffset.UTC);
        TicketCounterService afterService = new TicketCounterService(jdbcTemplate, afterMidnightIst, "Asia/Kolkata");
        String afterTicket = transactionTemplate.execute(s -> afterService.nextTicketNumber());
        assertEquals("CMP-2027-000001", afterTicket);
    }

    @Test
    @DisplayName("SlaCalculator computes exact seconds and sla_due_at from policy and sla_time_scale with injected Clock")
    void slaCalculatorAppliesTimeScaleAndInjectedClock() {
        Instant fixedNow = Instant.parse("2026-11-30T08:00:00Z");
        Clock fixedClock = Clock.fixed(fixedNow, ZoneOffset.UTC);
        SlaService calc = new SlaService(slaPolicyRepository, systemSettingAdminService, fixedClock);

        // Normal scale: 4h -> 14,400s
        SlaService.SlaWindow normal = calc.calculateForHours(4, 1.0, fixedNow);
        assertEquals(14_400L, normal.windowSeconds());
        assertEquals(fixedNow.plusSeconds(14_400L), normal.dueAt());

        // Demo scale: 1h * 0.016667 = 60s
        SlaService.SlaWindow demo = calc.calculateForHours(1, 0.016667, fixedNow);
        assertEquals(60L, demo.windowSeconds());
        assertEquals(fixedNow.plusSeconds(60L), demo.dueAt());

        // Seeded Water pipe burst (CRITICAL = 4h) against live DB policy
        UUID waterPipeCategoryId = UUID.fromString("c1000000-0000-0000-0000-000000000001");
        SlaService.SlaWindow dbWindow = calc.calculateInitialWindow(waterPipeCategoryId, PriorityLevel.CRITICAL);
        assertEquals(14_400L, dbWindow.windowSeconds());
        assertEquals(fixedNow.plusSeconds(14_400L), dbWindow.dueAt());
    }
}
