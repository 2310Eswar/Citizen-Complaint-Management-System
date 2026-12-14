package com.civic.complaints.service.sla;

import com.civic.complaints.entity.*;
import com.civic.complaints.repository.SlaPolicyRepository;
import com.civic.complaints.service.admin.SystemSettingAdminService;
import com.civic.complaints.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SlaMathsUnitTest {

    @Mock
    private SlaPolicyRepository slaPolicyRepository;

    @Mock
    private SystemSettingAdminService systemSettingAdminService;

    private MutableClock clock;
    private SlaService slaService;

    @BeforeEach
    void setUp() {
        clock = MutableClock.utc(Instant.parse("2026-06-15T10:00:00Z"));
        slaService = new SlaService(slaPolicyRepository, systemSettingAdminService, clock);
    }

    @Test
    @DisplayName("fraction() clamps cleanly between 0 and 1 and hits exact 0.75 and 0.90 thresholds")
    void fractionBoundaryMaths() {
        Instant start = clock.instant();
        Complaint c = Complaint.builder()
                .slaWindowSeconds(1000L)
                .slaDueAt(start.plusSeconds(1000))
                .status(ComplaintStatus.ASSIGNED)
                .build();

        assertEquals(0.0, slaService.fraction(c, start.minusSeconds(100)), 1e-6);
        assertEquals(0.0, slaService.fraction(c, start), 1e-6);
        assertEquals(SlaState.ON_TRACK, slaService.evaluateSlaState(c, start));

        assertEquals(0.5, slaService.fraction(c, start.plusSeconds(500)), 1e-6);
        assertEquals(SlaState.ON_TRACK, slaService.evaluateSlaState(c, start.plusSeconds(749)));

        // Exact 0.75 counts as WARNING_75
        assertEquals(0.75, slaService.fraction(c, start.plusSeconds(750)), 1e-6);
        assertEquals(SlaState.WARNING_75, slaService.evaluateSlaState(c, start.plusSeconds(750)));

        // Exact 0.90 counts as URGENT_90
        assertEquals(0.90, slaService.fraction(c, start.plusSeconds(900)), 1e-6);
        assertEquals(SlaState.URGENT_90, slaService.evaluateSlaState(c, start.plusSeconds(900)));

        // Exact 1.0 counts as BREACHED
        assertEquals(1.0, slaService.fraction(c, start.plusSeconds(1000)), 1e-6);
        assertEquals(SlaState.BREACHED, slaService.evaluateSlaState(c, start.plusSeconds(1000)));
        assertEquals(1.0, slaService.fraction(c, start.plusSeconds(1500)), 1e-6);
    }

    @Test
    @DisplayName("Idempotent pause and multi-cycle resume preserve sla_window_seconds and warning flags")
    void pauseAndResumeAcrossCycles() {
        Instant start = clock.instant();
        Complaint c = Complaint.builder()
                .slaWindowSeconds(1000L)
                .slaDueAt(start.plusSeconds(1000))
                .pausedDurationSeconds(0L)
                .warning75Sent(true)
                .warning90Sent(false)
                .status(ComplaintStatus.IN_PROGRESS)
                .build();

        // Pause at t=400 (fraction = 0.40)
        Instant pauseAt1 = start.plusSeconds(400);
        Instant firstPause = slaService.computePauseTimestamp(c, pauseAt1);
        assertEquals(pauseAt1, firstPause);
        c.setSlaPausedAt(firstPause);
        c.setStatus(ComplaintStatus.AWAITING_INFO);

        // Calling pause again at t=600 stays idempotent
        assertEquals(pauseAt1, slaService.computePauseTimestamp(c, start.plusSeconds(600)));
        assertEquals(0.40, slaService.fraction(c, start.plusSeconds(600)), 1e-6);
        assertEquals(SlaState.PAUSED, slaService.evaluateSlaState(c, start.plusSeconds(600)));

        // Resume at t=700 (300s pause) -> due_at shifts from +1000 to +1300, fraction stays 0.40
        SlaService.ResumeResult res1 = slaService.computeResume(c, start.plusSeconds(700));
        assertEquals(start.plusSeconds(1300), res1.newDueAt());
        assertEquals(300L, res1.totalPausedSeconds());

        c.setSlaDueAt(res1.newDueAt());
        c.setPausedDurationSeconds(res1.totalPausedSeconds());
        c.setSlaPausedAt(null);
        c.setStatus(ComplaintStatus.IN_PROGRESS);

        assertEquals(0.40, slaService.fraction(c, start.plusSeconds(700)), 1e-6);
        assertEquals(1000L, c.getSlaWindowSeconds());
        assertTrue(c.isWarning75Sent());
        assertFalse(c.isWarning90Sent());

        // Second pause at t=1100 (remaining = 200s -> fraction = 0.80) for 500s until t=1600
        c.setSlaPausedAt(start.plusSeconds(1100));
        SlaService.ResumeResult res2 = slaService.computeResume(c, start.plusSeconds(1600));
        assertEquals(start.plusSeconds(1800), res2.newDueAt());
        assertEquals(800L, res2.totalPausedSeconds());
        c.setSlaDueAt(res2.newDueAt());
        c.setSlaPausedAt(null);

        assertEquals(0.80, slaService.fraction(c, start.plusSeconds(1600)), 1e-6);
        assertEquals(SlaState.BREACHED, slaService.evaluateSlaState(c, start.plusSeconds(1800)));
    }

    @Test
    @DisplayName("sla_time_scale applies only to future windows; policy lookup falls back cleanly when missing")
    void timeScaleOnlyFutureAndPolicyFallback() {
        UUID catId = UUID.randomUUID();
        when(slaPolicyRepository.findByCategoryIdAndPriority(catId, PriorityLevel.HIGH))
                .thenReturn(Optional.of(SlaPolicy.builder()
                        .categoryId(catId).priority(PriorityLevel.HIGH)
                        .resolutionHours(10).escalationHours(4).build()));
        when(systemSettingAdminService.getCurrentSlaTimeScale()).thenReturn(1.0);

        Instant t0 = clock.instant();
        SlaService.SlaWindow runningWindow = slaService.calculateInitialWindow(catId, PriorityLevel.HIGH, t0);
        assertEquals(36000L, runningWindow.windowSeconds());
        assertEquals(t0.plusSeconds(36000L), runningWindow.dueAt());

        // Operator changes sla_time_scale to 0.01 (demo speed)
        when(systemSettingAdminService.getCurrentSlaTimeScale()).thenReturn(0.01);
        SlaService.SlaWindow futureEscWindow = slaService.calculateEscalationWindow(catId, PriorityLevel.HIGH, t0.plusSeconds(60));
        assertEquals(144L, futureEscWindow.windowSeconds());
        // Original running window remains unchanged
        assertEquals(36000L, runningWindow.windowSeconds());

        // Missing policy row falls back to documented defaults (MEDIUM = 24h / 12h)
        when(slaPolicyRepository.findByCategoryIdAndPriority(catId, PriorityLevel.MEDIUM)).thenReturn(Optional.empty());
        when(systemSettingAdminService.getCurrentSlaTimeScale()).thenReturn(1.0);
        SlaService.SlaWindow defaultWindow = slaService.calculateInitialWindow(catId, PriorityLevel.MEDIUM, t0);
        assertEquals(24L * 3600L, defaultWindow.windowSeconds());
    }

    @Test
    @DisplayName("Reopen increments sla_cycle, boosts priority (capped at CRITICAL), and determines MET vs BREACHED outcome")
    void reopenAndResolutionOutcome() {
        UUID catId = UUID.randomUUID();
        when(slaPolicyRepository.findByCategoryIdAndPriority(catId, PriorityLevel.MEDIUM)).thenReturn(Optional.empty());
        when(slaPolicyRepository.findByCategoryIdAndPriority(catId, PriorityLevel.CRITICAL)).thenReturn(Optional.empty());
        when(systemSettingAdminService.getCurrentSlaTimeScale()).thenReturn(1.0);

        Complaint low = Complaint.builder()
                .categoryId(catId)
                .priority(PriorityLevel.LOW)
                .slaCycle(1)
                .firstBreachedAt(null)
                .build();
        assertEquals(SlaOutcome.MET, slaService.determineResolutionOutcome(low));

        SlaService.ReopenSlaState reopened = slaService.computeRestartForReopen(low, clock.instant());
        assertEquals(PriorityLevel.MEDIUM, reopened.nextPriority());
        assertEquals(2, reopened.nextCycle());
        assertEquals(24L * 3600L, reopened.windowSeconds());

        Complaint criticalBreached = Complaint.builder()
                .categoryId(catId)
                .priority(PriorityLevel.CRITICAL)
                .slaCycle(3)
                .firstBreachedAt(clock.instant().minus(Duration.ofHours(1)))
                .build();
        assertEquals(SlaOutcome.BREACHED, slaService.determineResolutionOutcome(criticalBreached));
        SlaService.ReopenSlaState critReopen = slaService.computeRestartForReopen(criticalBreached, clock.instant());
        assertEquals(PriorityLevel.CRITICAL, critReopen.nextPriority());
        assertEquals(4, critReopen.nextCycle());
    }
}
