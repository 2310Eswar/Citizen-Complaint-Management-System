package com.civic.complaints.service.sla;

import com.civic.complaints.entity.*;
import com.civic.complaints.exception.ConflictException;
import com.civic.complaints.repository.ComplaintRepository;
import com.civic.complaints.repository.EscalationRepository;
import com.civic.complaints.service.admin.AdminAuditService;
import com.civic.complaints.service.complaint.HistoryService;
import com.civic.complaints.service.notification.MailTemplate;
import com.civic.complaints.service.sla.SlaEvents.ComplaintEscalatedEvent;
import com.civic.complaints.service.sla.SlaEvents.SlaFinalBreachEvent;
import com.civic.complaints.service.sla.SlaEvents.SlaWarningEvent;
import com.civic.complaints.service.workflow.ComplaintStateMachine;
import com.civic.complaints.service.workflow.ComplaintStateMachine.ActorContext;
import com.civic.complaints.service.workflow.ComplaintStateMachine.ComplaintEvent;
import com.civic.complaints.service.workflow.ComplaintStateMachine.TransitionCommand;
import com.civic.complaints.service.workflow.WorkflowNotificationService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.*;

/**
 * Core SLA batch tick processor.
 * Runs each candidate complaint inside its own REQUIRES_NEW transaction protected by
 * FOR UPDATE SKIP LOCKED + conditional optimistic SQL update + unique escalation key.
 */
@Service
@Slf4j
public class SlaEngineService {

    private final ComplaintRepository complaintRepository;
    private final EscalationRepository escalationRepository;
    private final SlaService slaService;
    private final EscalationHandlerResolver handlerResolver;
    private final ComplaintStateMachine stateMachine;
    private final HistoryService historyService;
    private final WorkflowNotificationService notificationService;
    private final AdminAuditService auditService;
    private final SchedulerStatusTracker statusTracker;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;
    private final TransactionTemplate requiresNewTx;

    public SlaEngineService(
            ComplaintRepository complaintRepository,
            EscalationRepository escalationRepository,
            SlaService slaService,
            EscalationHandlerResolver handlerResolver,
            ComplaintStateMachine stateMachine,
            HistoryService historyService,
            WorkflowNotificationService notificationService,
            AdminAuditService auditService,
            SchedulerStatusTracker statusTracker,
            ApplicationEventPublisher eventPublisher,
            Clock clock,
            PlatformTransactionManager txManager) {
        this.complaintRepository = complaintRepository;
        this.escalationRepository = escalationRepository;
        this.slaService = slaService;
        this.handlerResolver = handlerResolver;
        this.stateMachine = stateMachine;
        this.historyService = historyService;
        this.notificationService = notificationService;
        this.auditService = auditService;
        this.statusTracker = statusTracker;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
        this.requiresNewTx = new TransactionTemplate(txManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public record TickResult(
            Instant startedAt,
            Instant completedAt,
            long batchChecked,
            long warnings75Sent,
            long warnings90Sent,
            long escalationsProcessed,
            long finalBreaches,
            long failures
    ) {}

    public TickResult runTick() {
        Instant startedAt = clock.instant();
        long warn75 = 0;
        long warn90 = 0;
        long escalations = 0;
        long finalBreaches = 0;
        long failures = 0;
        String lastError = null;

        // 1. Escalations first (fraction >= 1.0): catch-up rule skips stale 75%/90% warnings on overdue tickets
        List<UUID> dueIds = complaintRepository.findDueForEscalationBatch(startedAt);
        for (UUID id : dueIds) {
            try {
                OutcomeKind outcome = processOneEscalationInNewTx(id, startedAt);
                if (outcome == OutcomeKind.ESCALATED) escalations++;
                else if (outcome == OutcomeKind.FINAL_BREACH) finalBreaches++;
            } catch (ConflictException | DataIntegrityViolationException raceEx) {
                log.debug("[SLA] Concurrent escalation skip for complaintId={}", id);
            } catch (Exception ex) {
                failures++;
                lastError = ex.getClass().getSimpleName() + ": " + ex.getMessage();
                log.error("[SLA] Failed processing escalation for complaintId={}: {}", id, ex.getMessage());
            }
        }

        // 2. Threshold warnings (0.75 <= fraction < 1.0)
        List<UUID> warnIds = complaintRepository.findThresholdWarningCandidatesBatch(startedAt);
        for (UUID id : warnIds) {
            try {
                OutcomeKind outcome = processOneWarningInNewTx(id, startedAt);
                if (outcome == OutcomeKind.WARN_75) warn75++;
                else if (outcome == OutcomeKind.WARN_90) warn90++;
            } catch (ConflictException raceEx) {
                log.debug("[SLA] Concurrent warning skip for complaintId={}", id);
            } catch (Exception ex) {
                failures++;
                lastError = ex.getClass().getSimpleName() + ": " + ex.getMessage();
                log.error("[SLA] Failed processing SLA warning for complaintId={}: {}", id, ex.getMessage());
            }
        }

        long totalChecked = (long) dueIds.size() + warnIds.size();
        Instant finishedAt = clock.instant();
        statusTracker.recordRun(startedAt, finishedAt, totalChecked, warn75, warn90,
                escalations, finalBreaches, failures, lastError);
        return new TickResult(startedAt, finishedAt, totalChecked, warn75, warn90, escalations, finalBreaches, failures);
    }

    private enum OutcomeKind {
        SKIPPED, WARN_75, WARN_90, ESCALATED, FINAL_BREACH
    }

    private OutcomeKind processOneEscalationInNewTx(UUID complaintId, Instant now) {
        return requiresNewTx.execute(status -> {
            Optional<Complaint> lockedOpt = complaintRepository.lockActiveUnpausedForUpdateSkipLocked(complaintId);
            if (lockedOpt.isEmpty()) {
                return OutcomeKind.SKIPPED;
            }
            Complaint c = lockedOpt.get();
            if (c.getFinalBreachAt() != null || now.isBefore(c.getSlaDueAt())) {
                return OutcomeKind.SKIPPED;
            }

            int currentLevel = c.getEscalationLevel() != null ? c.getEscalationLevel() : 0;
            if (currentLevel >= 3) {
                int updated = complaintRepository.markFinalLevel3BreachAtomically(c.getId(), c.getVersion(), now);
                if (updated == 0) {
                    return OutcomeKind.SKIPPED;
                }
                historyService.recordTransition(
                        c.getId(),
                        c.getStatus(),
                        c.getStatus(),
                        null,
                        "System",
                        false,
                        "Final Level 3 SLA deadline breached; flagged for public SLA report.",
                        now
                );
                Set<UUID> breachNotifyIds = new LinkedHashSet<>();
                if (c.getEscalationHandlerId() != null) breachNotifyIds.add(c.getEscalationHandlerId());
                handlerResolver.resolveActiveDepartmentHead(c.getDepartmentId()).ifPresent(breachNotifyIds::add);
                if (c.getAssignedOfficerId() != null) breachNotifyIds.add(c.getAssignedOfficerId());
                for (UUID officerId : breachNotifyIds) {
                    notificationService.notifyOfficerByOfficerId(
                            officerId,
                            c,
                            MailTemplate.ESCALATION_HANDLER,
                            c.getStatus(),
                            "Level 3 Final Breach",
                            "Level 3 Final Breach: " + c.getTicketNo(),
                            "Ticket " + c.getTicketNo() + " breached its final Level 3 SLA deadline."
                    );
                }
                auditService.record(
                        "SLA_FINAL_L3_BREACH",
                        "COMPLAINT",
                        c.getId(),
                        null,
                        Map.of("ticketNo", c.getTicketNo(), "escalationLevel", 3)
                );
                eventPublisher.publishEvent(new SlaFinalBreachEvent(
                        c.getId(), c.getTicketNo(),
                        c.getEscalationHandlerId() != null ? c.getEscalationHandlerId() : c.getAssignedOfficerId(),
                        now));
                return OutcomeKind.FINAL_BREACH;
            }

            UUID previousOfficerId = c.getEscalationHandlerId() != null
                    ? c.getEscalationHandlerId()
                    : handlerResolver.resolvePrimaryResponsibleOfficer(c).orElse(c.getAssignedOfficerId());
            Instant dueBefore = c.getSlaDueAt();

            EscalationHandlerResolver.ResolutionOutcome target = handlerResolver.resolveNextEscalation(c);
            int toLevel = target.toLevel();
            if (target.fallbackUsed()) {
                auditService.record(
                        "ESCALATION_NO_HANDLER",
                        "COMPLAINT",
                        c.getId(),
                        null,
                        Map.of("ticketNo", c.getTicketNo(), "fromLevel", currentLevel, "toLevel", toLevel)
                );
            }

            String skipNote = (target.skippedLevels() != null && !target.skippedLevels().isBlank())
                    ? " (skipped optional Level " + target.skippedLevels() + ")"
                    : "";
            stateMachine.transition(c, TransitionCommand.builder()
                    .event(ComplaintEvent.ESCALATE)
                    .actor(ActorContext.system())
                    .targetOfficerId(target.officerId())
                    .nextEscalationLevel(toLevel)
                    .unassignedQueueFlag(c.getAssignedOfficerId() == null)
                    .needsReassignmentFlag(target.fallbackUsed())
                    .remarks("SLA deadline missed; escalated from Level " + currentLevel + " to Level " + toLevel + skipNote)
                    .internalRemark(false)
                    .build());

            Complaint updated = complaintRepository.findById(c.getId()).orElse(c);
            escalationRepository.saveAndFlush(Escalation.builder()
                    .complaintId(c.getId())
                    .fromLevel(currentLevel)
                    .toLevel(toLevel)
                    .skippedLevels(target.skippedLevels())
                    .previousOfficerId(previousOfficerId)
                    .newOfficerId(target.officerId())
                    .breachReason("SLA window elapsed (" + c.getSlaWindowSeconds() + "s)")
                    .dueBefore(dueBefore)
                    .dueAfter(updated.getSlaDueAt())
                    .slaCycle(c.getSlaCycle())
                    .escalatedAt(now)
                    .build());

            String levelLabel = "Level " + toLevel;
            Set<UUID> escalationNotifyIds = new LinkedHashSet<>();
            if (target.officerId() != null) {
                escalationNotifyIds.add(target.officerId());
            }
            handlerResolver.resolveActiveDepartmentHead(c.getDepartmentId()).ifPresent(escalationNotifyIds::add);
            for (UUID notifyOfficerId : escalationNotifyIds) {
                notificationService.notifyOfficerByOfficerId(
                        notifyOfficerId,
                        updated,
                        MailTemplate.ESCALATION_HANDLER,
                        ComplaintStatus.ESCALATED,
                        levelLabel,
                        "Escalated to " + levelLabel + ": " + updated.getTicketNo(),
                        "Ticket " + updated.getTicketNo() + " escalated to " + levelLabel + skipNote + "."
                );
            }
            notificationService.notifyEscalationCitizens(updated, toLevel, ComplaintStatus.ESCALATED);

            eventPublisher.publishEvent(new ComplaintEscalatedEvent(
                    c.getId(), c.getTicketNo(), currentLevel, toLevel,
                    previousOfficerId, target.officerId(), dueBefore, updated.getSlaDueAt(), c.getSlaCycle()));

            return OutcomeKind.ESCALATED;
        });
    }

    private OutcomeKind processOneWarningInNewTx(UUID complaintId, Instant now) {
        return requiresNewTx.execute(status -> {
            Optional<Complaint> lockedOpt = complaintRepository.lockActiveUnpausedForUpdateSkipLocked(complaintId);
            if (lockedOpt.isEmpty()) {
                return OutcomeKind.SKIPPED;
            }
            Complaint c = lockedOpt.get();
            if (!now.isBefore(c.getSlaDueAt())) {
                // Overdue -> skip warning; escalation handles catch-up
                return OutcomeKind.SKIPPED;
            }

            double frac = slaService.fraction(c, now);
            UUID primaryOfficerId = handlerResolver.resolvePrimaryResponsibleOfficer(c).orElse(null);

            if (frac >= 0.90 && !c.isWarning90Sent()) {
                int updated = complaintRepository.updateWarningFlagsAtomically(
                        c.getId(), c.getVersion(), true, true, now);
                if (updated == 0) {
                    return OutcomeKind.SKIPPED;
                }
                Set<UUID> recipients90 = handlerResolver.resolveWarningRecipients(c, true);
                UUID supervisorCopy = recipients90.stream()
                        .filter(id -> !Objects.equals(id, primaryOfficerId))
                        .findFirst()
                        .orElse(null);
                for (UUID recipientId : recipients90) {
                    notificationService.notifyOfficerByOfficerId(
                            recipientId,
                            c,
                            MailTemplate.SLA_WARNING_90,
                            c.getStatus(),
                            "Level " + c.getEscalationLevel(),
                            "Urgent SLA 90% warning: " + c.getTicketNo(),
                            "Ticket " + c.getTicketNo() + " reached 90% of its SLA deadline."
                    );
                }
                eventPublisher.publishEvent(new SlaWarningEvent(
                        c.getId(), c.getTicketNo(), 90,
                        primaryOfficerId, supervisorCopy, c.getSlaDueAt()));
                return OutcomeKind.WARN_90;
            }

            if (frac >= 0.75 && !c.isWarning75Sent()) {
                int updated = complaintRepository.updateWarningFlagsAtomically(
                        c.getId(), c.getVersion(), true, c.isWarning90Sent(), now);
                if (updated == 0) {
                    return OutcomeKind.SKIPPED;
                }
                Set<UUID> recipients75 = handlerResolver.resolveWarningRecipients(c, false);
                UUID deptHeadCopy = recipients75.stream()
                        .filter(id -> !Objects.equals(id, primaryOfficerId))
                        .findFirst()
                        .orElse(null);
                for (UUID recipientId : recipients75) {
                    notificationService.notifyOfficerByOfficerId(
                            recipientId,
                            c,
                            MailTemplate.SLA_WARNING_75,
                            c.getStatus(),
                            "Level " + c.getEscalationLevel(),
                            "SLA 75% warning: " + c.getTicketNo(),
                            "Ticket " + c.getTicketNo() + " reached 75% of its SLA deadline."
                    );
                }
                eventPublisher.publishEvent(new SlaWarningEvent(
                        c.getId(), c.getTicketNo(), 75,
                        primaryOfficerId, deptHeadCopy, c.getSlaDueAt()));
                return OutcomeKind.WARN_75;
            }

            return OutcomeKind.SKIPPED;
        });
    }
}
