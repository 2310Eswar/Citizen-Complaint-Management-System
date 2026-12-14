package com.civic.complaints.service.sla;

import com.civic.complaints.entity.*;
import com.civic.complaints.repository.SlaPolicyRepository;
import com.civic.complaints.service.admin.SystemSettingAdminService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Single owner of all SLA maths, window calculations, pause/resume arithmetic,
 * threshold evaluation, resolution outcomes, and reopen cycles.
 * Every time calculation uses the injected java.time.Clock (or bound :now).
 */
@Service
@RequiredArgsConstructor
public class SlaService {

    private static final Map<PriorityLevel, int[]> DEFAULT_POLICY_HOURS = Map.of(
            PriorityLevel.CRITICAL, new int[]{4, 2},
            PriorityLevel.HIGH, new int[]{12, 6},
            PriorityLevel.MEDIUM, new int[]{24, 12},
            PriorityLevel.LOW, new int[]{48, 24}
    );

    private final SlaPolicyRepository slaPolicyRepository;
    private final SystemSettingAdminService systemSettingAdminService;
    private final Clock clock;

    public record SlaWindow(long windowSeconds, Instant dueAt) {}

    public record ResumeResult(Instant newDueAt, long totalPausedSeconds) {}

    public record ReopenSlaState(PriorityLevel nextPriority, int nextCycle, long windowSeconds, Instant dueAt) {}

    public Instant now() {
        return clock.instant();
    }

    public SlaWindow calculateInitialWindow(UUID categoryId, PriorityLevel priority) {
        return calculateInitialWindow(categoryId, priority, now());
    }

    public SlaWindow calculateInitialWindow(UUID categoryId, PriorityLevel priority, Instant startInstant) {
        int resolutionHours = resolvePolicyHours(categoryId, priority)[0];
        double scale = systemSettingAdminService.getCurrentSlaTimeScale();
        return calculateForHours(resolutionHours, scale, startInstant);
    }

    public SlaWindow calculateEscalationWindow(UUID categoryId, PriorityLevel priority, Instant startInstant) {
        int escalationHours = resolvePolicyHours(categoryId, priority)[1];
        double scale = systemSettingAdminService.getCurrentSlaTimeScale();
        return calculateForHours(escalationHours, scale, startInstant);
    }

    public SlaWindow calculateForHours(int hours, double slaTimeScale, Instant startInstant) {
        if (hours <= 0) {
            throw new IllegalArgumentException("SLA hours must be positive");
        }
        double effectiveScale = (Double.isFinite(slaTimeScale) && slaTimeScale > 0) ? slaTimeScale : 1.0;
        long windowSeconds = Math.max(1L, Math.round(hours * 3600.0 * effectiveScale));
        return new SlaWindow(windowSeconds, startInstant.plusSeconds(windowSeconds));
    }

    /**
     * Evaluates fraction(c, now) = clamp(1 - (sla_due_at - now) / sla_window_seconds, 0, 1).
     * While paused, evaluates at sla_paused_at so elapsed progress stays frozen.
     */
    public double fraction(Complaint complaint, Instant referenceNow) {
        if (complaint.getSlaDueAt() == null || complaint.getSlaWindowSeconds() == null) {
            return 0.0;
        }
        long windowMs = Math.max(1L, complaint.getSlaWindowSeconds()) * 1000L;
        Instant effectiveNow = (complaint.getSlaPausedAt() != null) ? complaint.getSlaPausedAt() : referenceNow;
        long remainingMs = complaint.getSlaDueAt().toEpochMilli() - effectiveNow.toEpochMilli();
        double raw = 1.0 - ((double) remainingMs / (double) windowMs);
        if (raw <= 0.0) return 0.0;
        if (raw >= 1.0) return 1.0;
        return raw;
    }

    /**
     * Boundary rules:
     * - If paused (sla_paused_at != null or status == AWAITING_INFO) -> PAUSED
     * - If now >= sla_due_at (fraction >= 1.0) -> BREACHED
     * - If fraction >= 0.90 -> URGENT_90
     * - If fraction >= 0.75 (exact 0.75 counts as reached) -> WARNING_75
     * - Otherwise -> ON_TRACK
     */
    public SlaState evaluateSlaState(Complaint complaint, Instant referenceNow) {
        if (complaint.getSlaPausedAt() != null || complaint.getStatus() == ComplaintStatus.AWAITING_INFO) {
            return SlaState.PAUSED;
        }
        if (complaint.getSlaDueAt() != null && !referenceNow.isBefore(complaint.getSlaDueAt())) {
            return SlaState.BREACHED;
        }
        double frac = fraction(complaint, referenceNow);
        if (frac >= 0.90) {
            return SlaState.URGENT_90;
        }
        if (frac >= 0.75) {
            return SlaState.WARNING_75;
        }
        return SlaState.ON_TRACK;
    }

    /**
     * Idempotent pause: preserves existing sla_paused_at if already paused.
     */
    public Instant computePauseTimestamp(Complaint complaint, Instant now) {
        return (complaint.getSlaPausedAt() != null) ? complaint.getSlaPausedAt() : now;
    }

    /**
     * Shifts sla_due_at forward by exact paused duration and preserves sla_window_seconds & warning flags.
     */
    public ResumeResult computeResume(Complaint complaint, Instant now) {
        long existingPaused = complaint.getPausedDurationSeconds() != null ? complaint.getPausedDurationSeconds() : 0L;
        if (complaint.getSlaPausedAt() == null) {
            return new ResumeResult(complaint.getSlaDueAt(), existingPaused);
        }
        long pausedDelta = Math.max(0L, Duration.between(complaint.getSlaPausedAt(), now).getSeconds());
        return new ResumeResult(
                complaint.getSlaDueAt().plusSeconds(pausedDelta),
                existingPaused + pausedDelta
        );
    }

    public SlaWindow startNewWindow(long windowSeconds, Instant now) {
        long safeSeconds = Math.max(1L, windowSeconds);
        return new SlaWindow(safeSeconds, now.plusSeconds(safeSeconds));
    }

    public SlaOutcome determineResolutionOutcome(Complaint complaint) {
        return (complaint.getFirstBreachedAt() == null) ? SlaOutcome.MET : SlaOutcome.BREACHED;
    }

    public ReopenSlaState computeRestartForReopen(Complaint complaint, Instant now) {
        PriorityLevel boosted = boostPriority(complaint.getPriority());
        int nextCycle = (complaint.getSlaCycle() != null ? complaint.getSlaCycle() : 1) + 1;
        SlaWindow fresh = calculateInitialWindow(complaint.getCategoryId(), boosted, now);
        return new ReopenSlaState(boosted, nextCycle, fresh.windowSeconds(), fresh.dueAt());
    }

    public PriorityLevel boostPriority(PriorityLevel current) {
        if (current == null) return PriorityLevel.MEDIUM;
        return switch (current) {
            case LOW -> PriorityLevel.MEDIUM;
            case MEDIUM -> PriorityLevel.HIGH;
            case HIGH, CRITICAL -> PriorityLevel.CRITICAL;
        };
    }

    private int[] resolvePolicyHours(UUID categoryId, PriorityLevel priority) {
        return slaPolicyRepository.findByCategoryIdAndPriority(categoryId, priority)
                .map(p -> new int[]{p.getResolutionHours(), p.getEscalationHours()})
                .orElseGet(() -> DEFAULT_POLICY_HOURS.getOrDefault(priority, new int[]{24, 12}));
    }
}
