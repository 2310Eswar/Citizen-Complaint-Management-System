package com.civic.complaints.service.sla;

import com.civic.complaints.dto.sla.SlaMonitoringDtos.SchedulerStatusDto;
import com.civic.complaints.dto.sla.SlaMonitoringDtos.SlaSummaryDto;
import com.civic.complaints.entity.*;
import com.civic.complaints.repository.ComplaintRepository;
import com.civic.complaints.repository.EscalationRepository;
import com.civic.complaints.repository.OfficerRepository;
import com.civic.complaints.security.AccessPolicy;
import com.civic.complaints.security.UserPrincipal;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
@RequiredArgsConstructor
public class SlaMonitoringService {

    private final ComplaintRepository complaintRepository;
    private final OfficerRepository officerRepository;
    private final EscalationRepository escalationRepository;
    private final SlaService slaService;
    private final SchedulerStatusTracker tracker;
    private final AccessPolicy accessPolicy;
    private final Clock clock;

    @Value("${app.sla.stale-awaiting-days:7}")
    private long staleAwaitingDays;

    @Transactional(readOnly = true)
    public SlaSummaryDto getOfficerSlaSummary() {
        UserPrincipal viewer = accessPolicy.currentUser();
        if (viewer == null || (viewer.getRole() != Role.OFFICER && viewer.getRole() != Role.ADMIN)) {
            throw new AccessDeniedException("Officer or Admin credentials required.");
        }
        Officer officer = (viewer.getRole() == Role.OFFICER)
                ? officerRepository.findByUserId(viewer.getId()).orElse(null) : null;

        Specification<Complaint> openScope = (root, query, cb) -> {
            List<Predicate> p = new ArrayList<>();
            p.add(cb.isNull(root.get("parentComplaintId")));
            p.add(cb.not(root.get("status").in(
                    ComplaintStatus.RESOLVED, ComplaintStatus.CLOSED, ComplaintStatus.REJECTED)));

            if (viewer.getRole() == Role.OFFICER) {
                int lvl = viewer.getOfficerLevel() != null ? viewer.getOfficerLevel() : 0;
                if (lvl == 0) {
                    UUID offId = officer != null ? officer.getId() : UUID.randomUUID();
                    p.add(cb.equal(root.get("assignedOfficerId"), offId));
                } else if (lvl == 1) {
                    p.add(cb.equal(root.get("departmentId"), viewer.getDepartmentId()));
                    UUID offId = officer != null ? officer.getId() : UUID.randomUUID();
                    p.add(cb.or(
                            cb.equal(root.get("wardHeadId"), offId),
                            cb.equal(root.get("escalationHandlerId"), offId),
                            cb.and(
                                    cb.isNull(root.get("wardHeadId")),
                                    cb.equal(root.get("wardId"), viewer.getWardId()),
                                    cb.not(root.get("status").in(ComplaintStatus.SUBMITTED, ComplaintStatus.REOPENED))
                            )
                    ));
                } else if (lvl == 2) {
                    p.add(cb.equal(root.get("departmentId"), viewer.getDepartmentId()));
                }
            }
            return cb.and(p.toArray(new Predicate[0]));
        };

        Instant now = clock.instant();
        Instant staleCutoff = now.minus(Math.max(1L, staleAwaitingDays), ChronoUnit.DAYS);
        List<Complaint> openComplaints = complaintRepository.findAll(openScope);

        Map<SlaState, Long> byState = new EnumMap<>(SlaState.class);
        for (SlaState s : SlaState.values()) {
            byState.put(s, 0L);
        }
        Map<Integer, Long> byLevel = new LinkedHashMap<>();
        for (int lvl = 0; lvl <= 3; lvl++) {
            byLevel.put(lvl, 0L);
        }

        long breachedCount = 0;
        long finalBreachCount = 0;
        long staleAwaitingCount = 0;

        for (Complaint c : openComplaints) {
            SlaState state = slaService.evaluateSlaState(c, now);
            byState.merge(state, 1L, Long::sum);
            byLevel.merge(c.getEscalationLevel() != null ? c.getEscalationLevel() : 0, 1L, Long::sum);
            if (state == SlaState.BREACHED || c.getFirstBreachedAt() != null) {
                breachedCount++;
            }
            if (c.getFinalBreachAt() != null) {
                finalBreachCount++;
            }
            if (c.getStatus() == ComplaintStatus.AWAITING_INFO
                    && c.getSlaPausedAt() != null
                    && c.getSlaPausedAt().isBefore(staleCutoff)) {
                staleAwaitingCount++;
            }
        }

        return SlaSummaryDto.builder()
                .totalOpen(openComplaints.size())
                .breachedCount(breachedCount)
                .finalBreachCount(finalBreachCount)
                .staleAwaitingInfoCount(staleAwaitingCount)
                .bySlaState(byState)
                .byEscalationLevel(byLevel)
                .serverTime(now)
                .build();
    }

    @Transactional(readOnly = true)
    public SchedulerStatusDto getAdminSchedulerStatus() {
        Instant now = clock.instant();
        List<Object[]> rows = complaintRepository.getOverdueLagStats(now);
        long overdueCount = 0L;
        Long oldestLagSeconds = null;

        if (!rows.isEmpty()) {
            Object[] row = rows.get(0);
            if (row[0] instanceof Number n) {
                overdueCount = n.longValue();
            }
            if (row[1] != null) {
                Instant oldestDue = toInstant(row[1]);
                if (oldestDue != null && !now.isBefore(oldestDue)) {
                    oldestLagSeconds = Duration.between(oldestDue, now).getSeconds();
                }
            }
        }

        return SchedulerStatusDto.builder()
                .lastRunAt(tracker.getLastRunAt().get())
                .lastCompletedAt(tracker.getLastCompletedAt().get())
                .lastBatchChecked(tracker.getLastBatchChecked().get())
                .lastWarnings75Sent(tracker.getLastWarnings75Sent().get())
                .lastWarnings90Sent(tracker.getLastWarnings90Sent().get())
                .lastEscalationsProcessed(tracker.getLastEscalationsProcessed().get())
                .lastFinalBreaches(tracker.getLastFinalBreaches().get())
                .lastFailureCount(tracker.getLastFailureCount().get())
                .totalFailures(tracker.getTotalFailures().get())
                .lastErrorMessage(tracker.getLastErrorMessage().get())
                .overdueCount(overdueCount)
                .oldestOverdueAgeSeconds(oldestLagSeconds)
                .serverTime(now)
                .build();
    }

    private Instant toInstant(Object val) {
        if (val instanceof Instant inst) return inst;
        if (val instanceof Timestamp ts) return ts.toInstant();
        if (val instanceof java.time.OffsetDateTime odt) return odt.toInstant();
        return null;
    }
}
