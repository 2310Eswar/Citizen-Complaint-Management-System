package com.civic.complaints.service.workflow;

import com.civic.complaints.entity.Complaint;
import com.civic.complaints.entity.ComplaintStatus;
import com.civic.complaints.entity.Ward;
import com.civic.complaints.repository.ComplaintRepository;
import com.civic.complaints.repository.OfficerRepository;
import com.civic.complaints.repository.WardRepository;
import com.civic.complaints.service.admin.AdminAuditService;
import com.civic.complaints.service.workflow.ComplaintStateMachine.ActorContext;
import com.civic.complaints.service.workflow.ComplaintStateMachine.ComplaintEvent;
import com.civic.complaints.service.workflow.ComplaintStateMachine.TransitionCommand;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Automated complaint routing engine and stale-submission ShedLock sweep.
 * Uses a per-department advisory lock so concurrent assignments select
 * least-loaded active officers
 * fairly without race-induced workload skew.
 */
@Service
@Slf4j
public class ComplaintAssignmentService {

    private final ComplaintRepository complaintRepository;
    private final OfficerRepository officerRepository;
    private final WardRepository wardRepository;
    private final ComplaintStateMachine stateMachine;
    private final WorkflowNotificationService notificationService;
    private final AdminAuditService auditService;
    private final Clock clock;
    private final TransactionTemplate requiresNewTx;

    public ComplaintAssignmentService(
            ComplaintRepository complaintRepository,
            OfficerRepository officerRepository,
            WardRepository wardRepository,
            ComplaintStateMachine stateMachine,
            WorkflowNotificationService notificationService,
            AdminAuditService auditService,
            Clock clock,
            PlatformTransactionManager txManager) {
        this.complaintRepository = complaintRepository;
        this.officerRepository = officerRepository;
        this.wardRepository = wardRepository;
        this.stateMachine = stateMachine;
        this.notificationService = notificationService;
        this.auditService = auditService;
        this.clock = clock;
        this.requiresNewTx = new TransactionTemplate(txManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Value("${app.assignment.retry-after-seconds:30}")
    private long retryAfterSeconds;

    @Value("${app.assignment.mode:MANUAL}")
    private String assignmentMode;

    private boolean isAutoMode() {
        return "AUTO".equalsIgnoreCase(assignmentMode != null ? assignmentMode.trim() : "MANUAL");
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void autoAssignAfterCommit(UUID complaintId) {
        if (!isAutoMode()) {
            handleManualIntakeNotification(complaintId);
            return;
        }
        routeComplaint(complaintId, ComplaintEvent.ASSIGN, "Auto-assigned on submission");
    }

    private void handleManualIntakeNotification(UUID complaintId) {
        Complaint complaint = complaintRepository.findById(complaintId).orElse(null);
        if (complaint == null
                || complaint.getParentComplaintId() != null
                || complaint.getStatus() != ComplaintStatus.SUBMITTED) {
            return;
        }
        Optional<UUID> activeHeadId = officerRepository.findActiveDeptHead(complaint.getDepartmentId())
                .map(com.civic.complaints.entity.Officer::getId);
        if (activeHeadId.isPresent()) {
            notificationService.notifyManualIntakePendingAssignment(complaint, activeHeadId.get());
        } else {
            auditService.record(
                    "NO_ACTIVE_DEPT_HEAD_BREAK_GLASS",
                    "COMPLAINT",
                    complaint.getId(),
                    null,
                    Map.of("ticketNo", complaint.getTicketNo(), "departmentId", complaint.getDepartmentId().toString())
            );
            notificationService.notifyAdminBreakGlassPending(complaint);
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public int reassignOpenComplaintsFromDeactivatedOfficer(UUID deactivatedOfficerId) {
        List<UUID> openIds = complaintRepository.findOpenRootIdsAssignedToOfficer(deactivatedOfficerId);
        if (!isAutoMode()) {
            int count = 0;
            for (UUID complaintId : openIds) {
                Complaint c = complaintRepository.findById(complaintId).orElse(null);
                if (c != null) {
                    c.setAssignedOfficerId(null);
                    c.setUnassignedQueue(true);
                    c.setNeedsReassignment(true);
                    c.setUpdatedAt(clock.instant());
                    complaintRepository.save(c);
                    officerRepository.findActiveDeptHead(c.getDepartmentId()).ifPresentOrElse(
                            head -> notificationService.notifyManualIntakePendingAssignment(c, head.getId()),
                            () -> notificationService.notifyAdminBreakGlassPending(c)
                    );
                    count++;
                }
            }
            return count;
        }
        int count = 0;
        for (UUID complaintId : openIds) {
            routeComplaint(complaintId, ComplaintEvent.REASSIGN,
                    "Auto-reassigned after previous officer deactivation");
            count++;
        }
        return count;
    }

    @Scheduled(fixedDelayString = "${app.assignment.sweep-rate-ms:60000}")
    @SchedulerLock(name = "submittedAssignmentSweep", lockAtMostFor = "PT4M", lockAtLeastFor = "PT5S")
    public void sweepStaleSubmittedComplaints() {
        if (!isAutoMode()) {
            return;
        }
        Instant cutoff = clock.instant().minusSeconds(Math.max(1L, retryAfterSeconds));
        int processed = sweepSubmittedOlderThan(cutoff);
        if (processed > 0) {
            log.info("[WORKFLOW] Stale SUBMITTED sweep routed {} complaint(s)", processed);
        }
    }

    public int sweepSubmittedOlderThan(Instant cutoff) {
        if (!isAutoMode()) {
            return 0;
        }
        List<UUID> staleIds = complaintRepository.findStaleSubmittedRootIds(cutoff);
        int routed = 0;
        for (UUID id : staleIds) {
            try {
                requiresNewTx.executeWithoutResult(
                        status -> routeComplaint(id, ComplaintEvent.ASSIGN, "Assigned by scheduled retry sweep"));
                routed++;
            } catch (Exception ex) {
                log.error("[WORKFLOW] Stale SUBMITTED sweep failed for complaintId={}: {}", id, ex.getMessage());
            }
        }
        return routed;
    }

    private void routeComplaint(UUID complaintId, ComplaintEvent event, String baseReason) {
        Complaint complaint = complaintRepository.findById(complaintId).orElse(null);
        if (complaint == null || complaint.getParentComplaintId() != null) {
            return;
        }
        if (event == ComplaintEvent.ASSIGN
                && complaint.getStatus() != ComplaintStatus.SUBMITTED
                && complaint.getStatus() != ComplaintStatus.REOPENED) {
            return;
        }

        // Coarse per-department advisory lock serializes workload counts cleanly during
        // parallel spikes.
        complaintRepository.acquireAdvisoryXactLock("assign:" + complaint.getDepartmentId());

        // Reload inside advisory lock to observe latest committed state and version
        complaint = complaintRepository.findById(complaintId).orElse(null);
        if (complaint == null
                || (event == ComplaintEvent.ASSIGN
                        && complaint.getStatus() != ComplaintStatus.SUBMITTED
                        && complaint.getStatus() != ComplaintStatus.REOPENED)) {
            return;
        }

        Ward ward = (complaint.getWardId() != null)
                ? wardRepository.findById(complaint.getWardId()).orElse(null)
                : null;

        boolean isWard99 = ward == null || ward.isProtected() || Integer.valueOf(99).equals(ward.getWardNumber());
        UUID selectedOfficerId = null;
        boolean unassignedQueue;
        boolean needsReassignment = false;
        String remarks;

        if (isWard99) {
            unassignedQueue = true;
            needsReassignment = true;
            remarks = baseReason + " -> Ward 99 Unassigned routed to department head queue (admin flagged)";
        } else {
            Optional<UUID> level0Officer = officerRepository.findLeastLoadedActiveOfficerInWard(
                    complaint.getDepartmentId(), ward.getId(), 0);
            if (level0Officer.isPresent()) {
                selectedOfficerId = level0Officer.get();
                unassignedQueue = false;
                remarks = baseReason + " -> least-loaded Level 0 ward officer";
            } else {
                Optional<UUID> level1Supervisor = officerRepository.findLeastLoadedActiveOfficerInWard(
                        complaint.getDepartmentId(), ward.getId(), 1);
                if (level1Supervisor.isPresent()) {
                    selectedOfficerId = level1Supervisor.get();
                    unassignedQueue = false;
                    remarks = baseReason + " -> fallback Level 1 ward supervisor";
                } else {
                    unassignedQueue = true;
                    needsReassignment = (event == ComplaintEvent.REASSIGN);
                    remarks = baseReason + " -> department head queue (no active ward officer)";
                }
            }
        }

        var transitionResult = stateMachine.transition(complaint, TransitionCommand.builder()
                .event(event)
                .actor(ActorContext.system())
                .targetOfficerId(selectedOfficerId)
                .unassignedQueueFlag(unassignedQueue)
                .needsReassignmentFlag(needsReassignment)
                .remarks(remarks)
                .internalRemark(false)
                .build());

        if (isWard99) {
            auditService.record(
                    "WARD99_ADMIN_FLAGGED",
                    "COMPLAINT",
                    complaint.getId(),
                    null,
                    Map.of("ticketNo", complaint.getTicketNo(), "wardNumber", 99));
        }

        Complaint refreshed = complaintRepository.findById(complaintId).orElse(complaint);
        notificationService.notifyAssignment(refreshed, selectedOfficerId, transitionResult.getToStatus());
    }
}
