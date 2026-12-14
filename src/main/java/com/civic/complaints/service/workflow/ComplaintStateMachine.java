package com.civic.complaints.service.workflow;

import com.civic.complaints.entity.AttachmentType;
import com.civic.complaints.entity.Complaint;
import com.civic.complaints.entity.ComplaintAction;
import com.civic.complaints.entity.ComplaintStatus;
import com.civic.complaints.entity.PriorityLevel;
import com.civic.complaints.entity.Role;
import com.civic.complaints.entity.SlaOutcome;
import com.civic.complaints.exception.BusinessException;
import com.civic.complaints.exception.ConflictException;
import com.civic.complaints.exception.InvalidStateTransitionException;
import com.civic.complaints.exception.UnprocessableEntityException;
import com.civic.complaints.repository.ComplaintAttachmentRepository;
import com.civic.complaints.repository.ComplaintRepository;
import com.civic.complaints.repository.OfficerRepository;
import com.civic.complaints.service.complaint.HistoryService;
import com.civic.complaints.service.sla.SlaService;
import lombok.Builder;
import lombok.RequiredArgsConstructor;
import lombok.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.*;

/**
 * Single authoritative table-driven state machine for Workflow V2 complaint lifecycle transitions.
 * Every status mutation flows through transition(...) so invalid transitions (409), RBAC scope checks (403),
 * preconditions (400/422), optimistic/conditional DB updates (409), and append-only history writes stay atomic.
 */
@Service
@RequiredArgsConstructor
public class ComplaintStateMachine {

    public enum ComplaintEvent {
        ASSIGN,
        REASSIGN,
        ACCEPT,
        COMPLETE_WORK,
        FORWARD_TO_HEAD,
        SEND_INFO_REQUEST,
        CITIZEN_REPLY,
        APPROVE_RESOLUTION,
        RETURN_FOR_REWORK,
        REJECT,
        ESCALATE,
        CLOSE,
        REOPEN
    }

    public enum AllowedActors {
        SYSTEM("System"),
        ASSIGNED_FIELD_OFFICER("Assigned Field Officer (Level 0)"),
        HEAD_OR_L3_ESCALATED_OR_BREAK_GLASS("Department Head (Level 2), Commissioner (when Level 3 escalated), or Break-Glass Super Admin"),
        WARD_HEAD_OR_HEAD_OR_L3_ESCALATED("Ward Head (Level 1), Department Head (Level 2), or Commissioner (when Level 3 escalated)"),
        WARD_HEAD_OR_HEAD_OR_L3_OR_BREAK_GLASS("Ward Head (Level 1), Department Head (Level 2), Commissioner (when Level 3 escalated), or Break-Glass Super Admin"),
        REASSIGN_ELIGIBLE("Department Head (Level 2), Ward Head (Level 1), or Commissioner (when Level 3 escalated)"),
        HEAD_OR_L3_IF_ESCALATED("Department Head (Level 2) or Commissioner (when Level 3 escalated)"),
        CITIZEN_OWNER_OR_LINKED("Citizen owner or linked reporter"),
        CITIZEN_OWNER("Citizen owner"),
        CITIZEN_OWNER_PHASE8_SYSTEM("Citizen owner (and System after auto-close window in Phase 8)");

        private final String label;

        AllowedActors(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    @Value
    public static class TransitionRule {
        ComplaintStatus fromStatus;
        ComplaintEvent event;
        ComplaintStatus toStatus;
        AllowedActors allowedActors;
        boolean requiresRemarks;
        boolean requiresAfterPhoto;
        boolean requiresCompletionReport;
        String preconditions;
        String sideEffects;
    }

    @Value
    @Builder
    public static class ActorContext {
        boolean systemActor;
        UUID userId;
        Role role;
        UUID officerId;
        Integer officerLevel;
        UUID departmentId;
        UUID wardId;
        String departmentName;
        boolean linkedCitizen;

        public static ActorContext system() {
            return ActorContext.builder().systemActor(true).build();
        }

        public String roleTitle() {
            if (systemActor || role == null) {
                return "System";
            }
            return switch (role) {
                case CITIZEN -> "Citizen";
                case ADMIN -> "Super Admin";
                case OFFICER -> {
                    int lvl = officerLevel != null ? officerLevel : 0;
                    yield switch (lvl) {
                        case 3 -> "Municipal Commissioner";
                        case 2 -> (departmentName != null && !departmentName.isBlank())
                                ? "Department Head, " + departmentName
                                : "Department Head";
                        case 1 -> "Ward Head";
                        default -> "Field Officer";
                    };
                }
            };
        }
    }

    @Value
    @Builder
    public static class TransitionCommand {
        ComplaintEvent event;
        ActorContext actor;
        String remarks;
        String completionReport;
        boolean internalRemark;
        Integer expectedVersion;
        UUID targetOfficerId;
        Integer targetOfficerLevel;
        Boolean unassignedQueueFlag;
        Boolean needsReassignmentFlag;
        Integer nextEscalationLevel;
    }

    @Value
    public static class TransitionResult {
        ComplaintStatus fromStatus;
        ComplaintStatus toStatus;
        Integer newVersion;
        Instant transitionedAt;
    }

    @Value
    public static class AllowedActionsSummary {
        List<ComplaintAction> allowedActions;
        Map<ComplaintAction, String> blockedReasons;
    }

    public static final List<TransitionRule> TRANSITION_TABLE = List.of(
            // SUBMITTED exits (Manual intake awaits Dept Head; System assigns only when APP_ASSIGNMENT_MODE=AUTO)
            new TransitionRule(ComplaintStatus.SUBMITTED, ComplaintEvent.ASSIGN, ComplaintStatus.WARD_ASSIGNED,
                    AllowedActors.HEAD_OR_L3_ESCALATED_OR_BREAK_GLASS, false, false, false,
                    "Active same-dept Ward Head (L1 -> WARD_ASSIGNED) or direct Field Officer (L0 -> ASSIGNED); reason required if cross-ward or L3",
                    "Sets ward_head_id (-> WARD_ASSIGNED) or assigned_officer_id (-> ASSIGNED); clears unassigned_queue"),
            new TransitionRule(ComplaintStatus.SUBMITTED, ComplaintEvent.SEND_INFO_REQUEST, ComplaintStatus.AWAITING_INFO,
                    AllowedActors.HEAD_OR_L3_IF_ESCALATED, true, false, false,
                    "Clarification prompt required",
                    "Saves previous_status = SUBMITTED; pauses SLA; notifies citizen"),
            new TransitionRule(ComplaintStatus.SUBMITTED, ComplaintEvent.REJECT, ComplaintStatus.REJECTED,
                    AllowedActors.HEAD_OR_L3_IF_ESCALATED, true, false, false,
                    "Rejection remarks required",
                    "Terminal rejection; notifies reporter(s)"),
            new TransitionRule(ComplaintStatus.SUBMITTED, ComplaintEvent.ESCALATE, ComplaintStatus.ESCALATED,
                    AllowedActors.SYSTEM, false, false, false,
                    "SLA breached while awaiting Dept Head assignment",
                    "Responsible party is L2 -> escalates to L3 Commissioner; sets status_before_escalation = SUBMITTED and escalation_handler_id"),

            // WARD_ASSIGNED exits (Department Head delegated to Ward Head; Ward Head delegates to Field Officer)
            new TransitionRule(ComplaintStatus.WARD_ASSIGNED, ComplaintEvent.ASSIGN, ComplaintStatus.ASSIGNED,
                    AllowedActors.WARD_HEAD_OR_HEAD_OR_L3_OR_BREAK_GLASS, false, false, false,
                    "Active same-dept Field Officer (Level 0); Ward Head L1 restricted to own ward",
                    "Sets assigned_officer_id and assigned_at; preserves ward_head_id; notifies Field Officer"),
            new TransitionRule(ComplaintStatus.WARD_ASSIGNED, ComplaintEvent.REASSIGN, ComplaintStatus.WARD_ASSIGNED,
                    AllowedActors.HEAD_OR_L3_IF_ESCALATED, true, false, false,
                    "Remarks + active same-dept Ward Head (L1) or direct Field Officer (L0 -> ASSIGNED)",
                    "Updates ward_head_id or switches directly to Field Officer"),
            new TransitionRule(ComplaintStatus.WARD_ASSIGNED, ComplaintEvent.SEND_INFO_REQUEST, ComplaintStatus.AWAITING_INFO,
                    AllowedActors.HEAD_OR_L3_IF_ESCALATED, true, false, false,
                    "Clarification prompt required",
                    "Saves previous_status = WARD_ASSIGNED; pauses SLA; notifies citizen"),
            new TransitionRule(ComplaintStatus.WARD_ASSIGNED, ComplaintEvent.REJECT, ComplaintStatus.REJECTED,
                    AllowedActors.HEAD_OR_L3_IF_ESCALATED, true, false, false,
                    "Rejection remarks required",
                    "Terminal rejection; notifies reporter(s)"),
            new TransitionRule(ComplaintStatus.WARD_ASSIGNED, ComplaintEvent.ESCALATE, ComplaintStatus.ESCALATED,
                    AllowedActors.SYSTEM, false, false, false,
                    "SLA breached while awaiting Ward Head Field Officer assignment",
                    "Responsible party is L1 Ward Head -> escalates to L2 Dept Head; sets status_before_escalation = WARD_ASSIGNED"),

            // ASSIGNED exits
            new TransitionRule(ComplaintStatus.ASSIGNED, ComplaintEvent.ACCEPT, ComplaintStatus.IN_PROGRESS,
                    AllowedActors.ASSIGNED_FIELD_OFFICER, false, false, false,
                    "Assigned Field Officer accepts task",
                    "Enters active field work; preserves sla_due_at"),
            new TransitionRule(ComplaintStatus.ASSIGNED, ComplaintEvent.REASSIGN, ComplaintStatus.ASSIGNED,
                    AllowedActors.REASSIGN_ELIGIBLE, true, false, false,
                    "Remarks + active same-dept Field Officer (L1 ward-only)",
                    "Transfers assigned_officer_id and refreshes assigned_at"),
            new TransitionRule(ComplaintStatus.ASSIGNED, ComplaintEvent.SEND_INFO_REQUEST, ComplaintStatus.AWAITING_INFO,
                    AllowedActors.HEAD_OR_L3_IF_ESCALATED, true, false, false,
                    "Clarification prompt required",
                    "Saves previous_status = ASSIGNED; pauses SLA; notifies citizen"),
            new TransitionRule(ComplaintStatus.ASSIGNED, ComplaintEvent.REJECT, ComplaintStatus.REJECTED,
                    AllowedActors.HEAD_OR_L3_IF_ESCALATED, true, false, false,
                    "Rejection remarks required",
                    "Terminal rejection; notifies reporter(s)"),
            new TransitionRule(ComplaintStatus.ASSIGNED, ComplaintEvent.ESCALATE, ComplaintStatus.ESCALATED,
                    AllowedActors.SYSTEM, false, false, false,
                    "SLA breached while assigned",
                    "Sets status_before_escalation = ASSIGNED; preserves assigned_officer_id; sets escalation_handler_id; advances escalation tier"),

            // IN_PROGRESS exits
            new TransitionRule(ComplaintStatus.IN_PROGRESS, ComplaintEvent.COMPLETE_WORK, ComplaintStatus.AWAITING_WARD_REVIEW,
                    AllowedActors.ASSIGNED_FIELD_OFFICER, false, true, true,
                    ">=1 AFTER photo (422 MISSING_AFTER_PHOTO) + completion report (422 MISSING_REPORT)",
                    "Stores completion_report; routes to AWAITING_WARD_REVIEW (or AWAITING_REVIEW if no Ward Head) internally hidden from citizen"),
            new TransitionRule(ComplaintStatus.IN_PROGRESS, ComplaintEvent.REASSIGN, ComplaintStatus.ASSIGNED,
                    AllowedActors.REASSIGN_ELIGIBLE, true, false, false,
                    "Remarks + active same-dept Field Officer",
                    "Transfers to new Field Officer in ASSIGNED state"),
            new TransitionRule(ComplaintStatus.IN_PROGRESS, ComplaintEvent.SEND_INFO_REQUEST, ComplaintStatus.AWAITING_INFO,
                    AllowedActors.HEAD_OR_L3_IF_ESCALATED, true, false, false,
                    "Clarification prompt required",
                    "Saves previous_status = IN_PROGRESS; pauses SLA; notifies citizen"),
            new TransitionRule(ComplaintStatus.IN_PROGRESS, ComplaintEvent.REJECT, ComplaintStatus.REJECTED,
                    AllowedActors.HEAD_OR_L3_IF_ESCALATED, true, false, false,
                    "Rejection remarks required",
                    "Terminal rejection; notifies reporter(s)"),
            new TransitionRule(ComplaintStatus.IN_PROGRESS, ComplaintEvent.ESCALATE, ComplaintStatus.ESCALATED,
                    AllowedActors.SYSTEM, false, false, false,
                    "SLA breached during field work",
                    "Sets status_before_escalation = IN_PROGRESS; preserves assigned_officer_id; sets escalation_handler_id; advances escalation tier"),

            // AWAITING_WARD_REVIEW exits (Field Officer completed visit; Ward Head reviews & updates Dept Head; SLA keeps running)
            new TransitionRule(ComplaintStatus.AWAITING_WARD_REVIEW, ComplaintEvent.FORWARD_TO_HEAD, ComplaintStatus.AWAITING_REVIEW,
                    AllowedActors.WARD_HEAD_OR_HEAD_OR_L3_ESCALATED, true, true, true,
                    "Ward Head verification/update remarks + >=1 AFTER photo + completion report",
                    "Stores ward_review_note; internal transition to Department Head review (AWAITING_REVIEW); notifies Dept Head"),
            new TransitionRule(ComplaintStatus.AWAITING_WARD_REVIEW, ComplaintEvent.RETURN_FOR_REWORK, ComplaintStatus.IN_PROGRESS,
                    AllowedActors.WARD_HEAD_OR_HEAD_OR_L3_ESCALATED, true, false, false,
                    "Internal rework feedback required",
                    "Internal transition back to Field Officer (hidden from citizen)"),
            new TransitionRule(ComplaintStatus.AWAITING_WARD_REVIEW, ComplaintEvent.REASSIGN, ComplaintStatus.ASSIGNED,
                    AllowedActors.REASSIGN_ELIGIBLE, true, false, false,
                    "Remarks + active same-dept Field Officer",
                    "Reassigns task to another Field Officer in ASSIGNED"),
            new TransitionRule(ComplaintStatus.AWAITING_WARD_REVIEW, ComplaintEvent.SEND_INFO_REQUEST, ComplaintStatus.AWAITING_INFO,
                    AllowedActors.HEAD_OR_L3_IF_ESCALATED, true, false, false,
                    "Clarification prompt required",
                    "Saves previous_status = AWAITING_WARD_REVIEW; pauses SLA; notifies citizen"),
            new TransitionRule(ComplaintStatus.AWAITING_WARD_REVIEW, ComplaintEvent.REJECT, ComplaintStatus.REJECTED,
                    AllowedActors.HEAD_OR_L3_IF_ESCALATED, true, false, false,
                    "Rejection remarks required",
                    "Terminal rejection; notifies reporter(s)"),
            new TransitionRule(ComplaintStatus.AWAITING_WARD_REVIEW, ComplaintEvent.ESCALATE, ComplaintStatus.ESCALATED,
                    AllowedActors.SYSTEM, false, false, false,
                    "SLA breached while awaiting Ward Head review",
                    "Responsible party is L1 Ward Head -> escalates to L2 Dept Head; sets status_before_escalation = AWAITING_WARD_REVIEW; preserves ward_head_id and assigned_officer_id"),

            // AWAITING_REVIEW exits (Department Head reviewing Ward Head & Field Officer updates; SLA keeps running)
            new TransitionRule(ComplaintStatus.AWAITING_REVIEW, ComplaintEvent.APPROVE_RESOLUTION, ComplaintStatus.RESOLVED,
                    AllowedActors.HEAD_OR_L3_IF_ESCALATED, true, true, true,
                    "Approval message + >=1 AFTER photo (422 MISSING_AFTER_PHOTO) + completion report (422 MISSING_REPORT)",
                    "Marks selected AFTER photos citizen_visible; sets resolved_at and sla_outcome; notifies citizen"),
            new TransitionRule(ComplaintStatus.AWAITING_REVIEW, ComplaintEvent.RETURN_FOR_REWORK, ComplaintStatus.IN_PROGRESS,
                    AllowedActors.HEAD_OR_L3_IF_ESCALATED, true, false, false,
                    "Internal rework feedback required",
                    "Internal transition back to Field Officer (hidden from citizen)"),
            new TransitionRule(ComplaintStatus.AWAITING_REVIEW, ComplaintEvent.REASSIGN, ComplaintStatus.ASSIGNED,
                    AllowedActors.REASSIGN_ELIGIBLE, true, false, false,
                    "Remarks + active same-dept Field Officer",
                    "Reassigns task to another Field Officer in ASSIGNED"),
            new TransitionRule(ComplaintStatus.AWAITING_REVIEW, ComplaintEvent.SEND_INFO_REQUEST, ComplaintStatus.AWAITING_INFO,
                    AllowedActors.HEAD_OR_L3_IF_ESCALATED, true, false, false,
                    "Clarification prompt required",
                    "Saves previous_status = AWAITING_REVIEW; pauses SLA; notifies citizen"),
            new TransitionRule(ComplaintStatus.AWAITING_REVIEW, ComplaintEvent.REJECT, ComplaintStatus.REJECTED,
                    AllowedActors.HEAD_OR_L3_IF_ESCALATED, true, false, false,
                    "Rejection remarks required",
                    "Terminal rejection; notifies reporter(s)"),
            new TransitionRule(ComplaintStatus.AWAITING_REVIEW, ComplaintEvent.ESCALATE, ComplaintStatus.ESCALATED,
                    AllowedActors.SYSTEM, false, false, false,
                    "SLA breached while awaiting Dept Head review",
                    "Responsible party is L2 -> escalates to L3 Commissioner; sets status_before_escalation = AWAITING_REVIEW; preserves assigned_officer_id"),

            // AWAITING_INFO exits (paused in SLA; returns strictly to stored previous_status; never escalated while paused)
            new TransitionRule(ComplaintStatus.AWAITING_INFO, ComplaintEvent.CITIZEN_REPLY, ComplaintStatus.IN_PROGRESS,
                    AllowedActors.CITIZEN_OWNER_OR_LINKED, false, false, false,
                    "Citizen owner or linked reporter submits reply",
                    "Restores exact stored previous_status (SUBMITTED/WARD_ASSIGNED/ASSIGNED/IN_PROGRESS/AWAITING_WARD_REVIEW/AWAITING_REVIEW/ESCALATED/REOPENED); preserves status_before_escalation if ESCALATED; shifts sla_due_at by paused duration"),

            // ESCALATED exits (status_before_escalation preserved across escalations & AWAITING_INFO pause; cleared when leaving ESCALATED)
            new TransitionRule(ComplaintStatus.ESCALATED, ComplaintEvent.ASSIGN, ComplaintStatus.ASSIGNED,
                    AllowedActors.WARD_HEAD_OR_HEAD_OR_L3_OR_BREAK_GLASS, false, false, false,
                    "Unassigned escalated complaint assigned to active Ward Head (L1 -> WARD_ASSIGNED) or Field Officer (L0 -> ASSIGNED)",
                    "Returns to WARD_ASSIGNED or ASSIGNED; clears status_before_escalation"),
            new TransitionRule(ComplaintStatus.ESCALATED, ComplaintEvent.ACCEPT, ComplaintStatus.IN_PROGRESS,
                    AllowedActors.ASSIGNED_FIELD_OFFICER, false, false, false,
                    "Assigned Field Officer starts/resumes work when not already complete (status_before_escalation not in AWAITING_WARD_REVIEW/AWAITING_REVIEW)",
                    "Returns to IN_PROGRESS; clears status_before_escalation"),
            new TransitionRule(ComplaintStatus.ESCALATED, ComplaintEvent.COMPLETE_WORK, ComplaintStatus.AWAITING_WARD_REVIEW,
                    AllowedActors.ASSIGNED_FIELD_OFFICER, false, true, true,
                    "Assigned Field Officer & work not already complete + >=1 AFTER photo + completion report",
                    "Transitions to AWAITING_WARD_REVIEW (or AWAITING_REVIEW if no Ward Head) internally; clears status_before_escalation"),
            new TransitionRule(ComplaintStatus.ESCALATED, ComplaintEvent.FORWARD_TO_HEAD, ComplaintStatus.AWAITING_REVIEW,
                    AllowedActors.WARD_HEAD_OR_HEAD_OR_L3_ESCALATED, true, true, true,
                    "Escalated from AWAITING_WARD_REVIEW (or completed artifacts present) + Ward Head remarks",
                    "Promotes to AWAITING_REVIEW internally; stores ward_review_note; clears status_before_escalation"),
            new TransitionRule(ComplaintStatus.ESCALATED, ComplaintEvent.APPROVE_RESOLUTION, ComplaintStatus.RESOLVED,
                    AllowedActors.HEAD_OR_L3_IF_ESCALATED, true, true, true,
                    "Approval message + >=1 AFTER photo (422 MISSING_AFTER_PHOTO) + completion report (422 MISSING_REPORT)",
                    "Resolves escalated complaint; sets resolved_at & visible photos; clears status_before_escalation"),
            new TransitionRule(ComplaintStatus.ESCALATED, ComplaintEvent.RETURN_FOR_REWORK, ComplaintStatus.IN_PROGRESS,
                    AllowedActors.WARD_HEAD_OR_HEAD_OR_L3_ESCALATED, true, false, false,
                    "Completed work awaiting review (status_before_escalation in AWAITING_WARD_REVIEW/AWAITING_REVIEW or review artifacts present) + internal rework feedback",
                    "Returns to IN_PROGRESS for assigned Field Officer; clears status_before_escalation"),
            new TransitionRule(ComplaintStatus.ESCALATED, ComplaintEvent.REASSIGN, ComplaintStatus.ASSIGNED,
                    AllowedActors.REASSIGN_ELIGIBLE, true, false, false,
                    "Remarks + active same-dept Field Officer",
                    "Returns to ASSIGNED for new Field Officer regardless of status_before_escalation; clears status_before_escalation"),
            new TransitionRule(ComplaintStatus.ESCALATED, ComplaintEvent.SEND_INFO_REQUEST, ComplaintStatus.AWAITING_INFO,
                    AllowedActors.HEAD_OR_L3_IF_ESCALATED, true, false, false,
                    "Clarification prompt required",
                    "Saves previous_status = ESCALATED (preserves status_before_escalation); pauses SLA"),
            new TransitionRule(ComplaintStatus.ESCALATED, ComplaintEvent.REJECT, ComplaintStatus.REJECTED,
                    AllowedActors.HEAD_OR_L3_IF_ESCALATED, true, false, false,
                    "Citizen-facing rejection remarks required",
                    "Terminal rejection; clears status_before_escalation"),
            new TransitionRule(ComplaintStatus.ESCALATED, ComplaintEvent.ESCALATE, ComplaintStatus.ESCALATED,
                    AllowedActors.SYSTEM, false, false, false,
                    "Next SLA tier breached while ESCALATED",
                    "Preserves assigned_officer_id and status_before_escalation; updates escalation_handler_id & tier up to L3"),

            // RESOLVED exits
            new TransitionRule(ComplaintStatus.RESOLVED, ComplaintEvent.CLOSE, ComplaintStatus.CLOSED,
                    AllowedActors.CITIZEN_OWNER_PHASE8_SYSTEM, false, false, false,
                    "Citizen owner closes complaint (System auto-close after window deferred to Phase 8)",
                    "Terminal closure; sets closed_at = now (System edge added only in Phase 8)"),
            new TransitionRule(ComplaintStatus.RESOLVED, ComplaintEvent.REOPEN, ComplaintStatus.REOPENED,
                    AllowedActors.CITIZEN_OWNER, true, false, false,
                    "Citizen reopen reason within reopen window",
                    "Reopens issue; clears resolved_at, assigned_officer_id, escalation_handler_id; restarts SLA cycle"),

            // REOPENED exits
            new TransitionRule(ComplaintStatus.REOPENED, ComplaintEvent.ASSIGN, ComplaintStatus.ASSIGNED,
                    AllowedActors.HEAD_OR_L3_ESCALATED_OR_BREAK_GLASS, false, false, false,
                    "Dept Head assigns reopened ticket to active Field Officer",
                    "Sets assigned_officer_id"),
            new TransitionRule(ComplaintStatus.REOPENED, ComplaintEvent.REASSIGN, ComplaintStatus.ASSIGNED,
                    AllowedActors.REASSIGN_ELIGIBLE, true, false, false,
                    "Remarks + active same-dept Field Officer",
                    "Transfers handler to target Field Officer"),
            new TransitionRule(ComplaintStatus.REOPENED, ComplaintEvent.SEND_INFO_REQUEST, ComplaintStatus.AWAITING_INFO,
                    AllowedActors.HEAD_OR_L3_IF_ESCALATED, true, false, false,
                    "Clarification prompt required",
                    "Saves previous_status = REOPENED; pauses SLA"),
            new TransitionRule(ComplaintStatus.REOPENED, ComplaintEvent.REJECT, ComplaintStatus.REJECTED,
                    AllowedActors.HEAD_OR_L3_IF_ESCALATED, true, false, false,
                    "Citizen-facing rejection reason required",
                    "Terminal rejection; records audit log entry; notifies reporter(s)"),
            new TransitionRule(ComplaintStatus.REOPENED, ComplaintEvent.ESCALATE, ComplaintStatus.ESCALATED,
                    AllowedActors.SYSTEM, false, false, false,
                    "Reopened SLA breached",
                    "Responsible party L2 -> escalates to L3 Commissioner; sets status_before_escalation = REOPENED")
    );

    private final ComplaintRepository complaintRepository;
    private final ComplaintAttachmentRepository attachmentRepository;
    private final OfficerRepository officerRepository;
    private final HistoryService historyService;
    private final SlaService slaService;
    private final Clock clock;

    @Transactional(propagation = Propagation.MANDATORY)
    public TransitionResult transition(Complaint complaint, TransitionCommand command) {
        if (complaint.getParentComplaintId() != null) {
            throw new InvalidStateTransitionException(
                    "Lifecycle actions apply only to root complaints; child reports reflect their parent's status.");
        }

        ComplaintStatus currentStatus = complaint.getStatus();
        TransitionRule rule = TRANSITION_TABLE.stream()
                .filter(r -> r.getFromStatus() == currentStatus && r.getEvent() == command.getEvent())
                .findFirst()
                .orElseThrow(() -> new InvalidStateTransitionException(
                        "Cannot execute " + command.getEvent() + " when complaint is in status " + currentStatus));

        verifyActorPermission(complaint, rule.getAllowedActors(), command.getActor(), command.getEvent());

        if (command.getExpectedVersion() != null
                && !Objects.equals(complaint.getVersion(), command.getExpectedVersion())) {
            throw new ConflictException(
                    "Complaint was updated concurrently. Expected version "
                            + complaint.getVersion() + " but received " + command.getExpectedVersion() + ".");
        }

        String normalizedRemarks = command.getRemarks() != null ? command.getRemarks().trim() : "";
        String normalizedReport = command.getCompletionReport() != null ? command.getCompletionReport().trim() : "";

        if (rule.isRequiresRemarks() && normalizedRemarks.isBlank()) {
            throw new BusinessException("Remarks are required for " + command.getEvent() + " transition.");
        }

        boolean hasAfterPhoto = attachmentRepository.existsByComplaintIdAndAttachmentType(complaint.getId(), AttachmentType.AFTER);
        boolean hasReport = complaint.getCompletionReport() != null && !complaint.getCompletionReport().isBlank();

        if (currentStatus == ComplaintStatus.ESCALATED) {
            if (command.getEvent() == ComplaintEvent.COMPLETE_WORK) {
                if (complaint.getStatusBeforeEscalation() == ComplaintStatus.AWAITING_REVIEW
                        || complaint.getStatusBeforeEscalation() == ComplaintStatus.AWAITING_WARD_REVIEW) {
                    throw new InvalidStateTransitionException(
                            "Work is already complete and awaiting review; COMPLETE_WORK cannot be executed again.");
                }
                if (complaint.getAssignedOfficerId() == null) {
                    throw new InvalidStateTransitionException(
                            "Complaint must be assigned to a Field Officer before work can be completed.");
                }
            }
            if (command.getEvent() == ComplaintEvent.ACCEPT
                    && (complaint.getStatusBeforeEscalation() == ComplaintStatus.AWAITING_REVIEW
                        || complaint.getStatusBeforeEscalation() == ComplaintStatus.AWAITING_WARD_REVIEW)) {
                throw new InvalidStateTransitionException(
                        "Work is already complete and awaiting review; use FORWARD_TO_HEAD, APPROVE_RESOLUTION, or RETURN_FOR_REWORK.");
            }
            if (command.getEvent() == ComplaintEvent.FORWARD_TO_HEAD) {
                ComplaintStatus priorStage = complaint.getStatusBeforeEscalation();
                boolean eligible = priorStage == ComplaintStatus.AWAITING_WARD_REVIEW
                        || (priorStage == null && (hasAfterPhoto || hasReport));
                if (!eligible) {
                    throw new InvalidStateTransitionException(
                            "FORWARD_TO_HEAD requires completed work awaiting Ward Head review.");
                }
            }
            if (command.getEvent() == ComplaintEvent.RETURN_FOR_REWORK) {
                ComplaintStatus priorStage = complaint.getStatusBeforeEscalation();
                boolean eligible = priorStage == ComplaintStatus.AWAITING_REVIEW
                        || priorStage == ComplaintStatus.AWAITING_WARD_REVIEW
                        || (priorStage == null && (hasAfterPhoto || hasReport));
                if (!eligible) {
                    throw new InvalidStateTransitionException(
                            "RETURN_FOR_REWORK requires completed work awaiting review.");
                }
            }
        }

        if (rule.isRequiresAfterPhoto() && !hasAfterPhoto) {
            throw new UnprocessableEntityException(
                    "MISSING_AFTER_PHOTO: At least one AFTER resolution photo must be attached.");
        }

        if (rule.isRequiresCompletionReport()) {
            String effectiveReport = command.getEvent() == ComplaintEvent.COMPLETE_WORK
                    ? (!normalizedReport.isBlank() ? normalizedReport : normalizedRemarks)
                    : complaint.getCompletionReport();
            if (effectiveReport == null || effectiveReport.isBlank()) {
                throw new UnprocessableEntityException(
                        "MISSING_REPORT: Completion report is required.");
            }
        }

        ComplaintStatus targetStatus = rule.getToStatus();
        if (command.getEvent() == ComplaintEvent.CITIZEN_REPLY && complaint.getPreviousStatus() != null) {
            targetStatus = complaint.getPreviousStatus();
        } else if (command.getEvent() == ComplaintEvent.ASSIGN) {
            targetStatus = Integer.valueOf(1).equals(command.getTargetOfficerLevel())
                    ? ComplaintStatus.WARD_ASSIGNED
                    : ComplaintStatus.ASSIGNED;
        } else if (command.getEvent() == ComplaintEvent.REASSIGN) {
            targetStatus = (currentStatus == ComplaintStatus.WARD_ASSIGNED
                    && Integer.valueOf(1).equals(command.getTargetOfficerLevel()))
                    ? ComplaintStatus.WARD_ASSIGNED
                    : ComplaintStatus.ASSIGNED;
        } else if (command.getEvent() == ComplaintEvent.COMPLETE_WORK) {
            targetStatus = (complaint.getWardHeadId() != null)
                    ? ComplaintStatus.AWAITING_WARD_REVIEW
                    : ComplaintStatus.AWAITING_REVIEW;
        }

        Instant now = clock.instant();

        ComplaintStatus nextPreviousStatus = complaint.getPreviousStatus();
        ComplaintStatus nextStatusBeforeEscalation = complaint.getStatusBeforeEscalation();
        PriorityLevel nextPriority = complaint.getPriority();
        UUID nextWardHeadId = complaint.getWardHeadId();
        String nextWardReviewNote = complaint.getWardReviewNote();
        UUID nextAssignedOfficerId = complaint.getAssignedOfficerId();
        Instant nextAssignedAt = complaint.getAssignedAt();
        UUID nextEscalationHandlerId = complaint.getEscalationHandlerId();
        String nextCompletionReport = complaint.getCompletionReport();
        boolean nextUnassignedQueue = complaint.isUnassignedQueue();
        boolean nextNeedsReassignment = complaint.isNeedsReassignment();
        long nextSlaWindowSeconds = complaint.getSlaWindowSeconds();
        Instant nextSlaDueAt = complaint.getSlaDueAt();
        Instant nextSlaPausedAt = complaint.getSlaPausedAt();
        long nextPausedDurationSeconds = complaint.getPausedDurationSeconds() != null
                ? complaint.getPausedDurationSeconds() : 0L;
        boolean nextWarn75 = complaint.isWarning75Sent();
        boolean nextWarn90 = complaint.isWarning90Sent();
        int nextSlaCycle = complaint.getSlaCycle() != null ? complaint.getSlaCycle() : 1;
        Instant nextFirstBreachedAt = complaint.getFirstBreachedAt();
        Instant nextFinalBreachAt = complaint.getFinalBreachAt();
        SlaOutcome nextSlaOutcome = complaint.getSlaOutcome();
        boolean nextPublicSlaFlagged = complaint.isPublicSlaFlagged();
        Instant nextReopenedAt = complaint.getReopenedAt();
        Instant nextResolvedAt = complaint.getResolvedAt();
        Instant nextClosedAt = complaint.getClosedAt();
        int nextEscalationLevel = complaint.getEscalationLevel();

        switch (command.getEvent()) {
            case ASSIGN, REASSIGN -> {
                if (Integer.valueOf(1).equals(command.getTargetOfficerLevel())) {
                    nextWardHeadId = command.getTargetOfficerId();
                    nextAssignedOfficerId = null;
                    nextAssignedAt = now;
                } else {
                    nextAssignedOfficerId = command.getTargetOfficerId();
                    nextAssignedAt = (nextAssignedOfficerId != null) ? now : null;
                }
                nextUnassignedQueue = Boolean.TRUE.equals(command.getUnassignedQueueFlag());
                nextNeedsReassignment = Boolean.TRUE.equals(command.getNeedsReassignmentFlag());
            }
            case ACCEPT -> {
                if (nextAssignedOfficerId == null && command.getActor().getOfficerId() != null) {
                    nextAssignedOfficerId = command.getActor().getOfficerId();
                    nextAssignedAt = now;
                }
                nextUnassignedQueue = false;
                nextNeedsReassignment = false;
            }
            case COMPLETE_WORK -> {
                nextCompletionReport = !normalizedReport.isBlank() ? normalizedReport : normalizedRemarks;
                nextUnassignedQueue = false;
                nextNeedsReassignment = false;
            }
            case FORWARD_TO_HEAD -> {
                nextWardReviewNote = normalizedRemarks;
                nextUnassignedQueue = false;
                nextNeedsReassignment = false;
            }
            case SEND_INFO_REQUEST -> {
                nextPreviousStatus = currentStatus;
                nextSlaPausedAt = slaService.computePauseTimestamp(complaint, now);
            }
            case CITIZEN_REPLY -> {
                SlaService.ResumeResult resumed = slaService.computeResume(complaint, now);
                nextSlaDueAt = resumed.newDueAt();
                nextPausedDurationSeconds = resumed.totalPausedSeconds();
                nextSlaPausedAt = null;
                nextPreviousStatus = null;
            }
            case APPROVE_RESOLUTION -> {
                nextResolvedAt = now;
                nextUnassignedQueue = false;
                nextNeedsReassignment = false;
                nextSlaOutcome = slaService.determineResolutionOutcome(complaint);
            }
            case RETURN_FOR_REWORK -> {
                nextUnassignedQueue = false;
                nextNeedsReassignment = false;
            }
            case REJECT -> {
                nextUnassignedQueue = false;
                nextNeedsReassignment = false;
            }
            case ESCALATE -> {
                if (currentStatus != ComplaintStatus.ESCALATED) {
                    nextStatusBeforeEscalation = currentStatus;
                }
                nextEscalationLevel = command.getNextEscalationLevel() != null
                        ? Math.min(3, Math.max(0, command.getNextEscalationLevel()))
                        : Math.min(3, nextEscalationLevel + 1);
                // Escalation NEVER overwrites assigned_officer_id; sets escalation_handler_id instead.
                if (command.getTargetOfficerId() != null) {
                    nextEscalationHandlerId = command.getTargetOfficerId();
                }
                nextPreviousStatus = null;
                nextUnassignedQueue = Boolean.TRUE.equals(command.getUnassignedQueueFlag());
                nextNeedsReassignment = Boolean.TRUE.equals(command.getNeedsReassignmentFlag());
                SlaService.SlaWindow escWin = slaService.calculateEscalationWindow(
                        complaint.getCategoryId(), complaint.getPriority(), now);
                nextSlaWindowSeconds = escWin.windowSeconds();
                nextSlaDueAt = escWin.dueAt();
                nextSlaPausedAt = null;
                nextWarn75 = false;
                nextWarn90 = false;
                if (nextFirstBreachedAt == null) {
                    nextFirstBreachedAt = now;
                }
            }
            case CLOSE -> nextClosedAt = now;
            case REOPEN -> {
                SlaService.ReopenSlaState reopened = slaService.computeRestartForReopen(complaint, now);
                nextPriority = reopened.nextPriority();
                nextSlaCycle = reopened.nextCycle();
                nextSlaWindowSeconds = reopened.windowSeconds();
                nextSlaDueAt = reopened.dueAt();
                nextWarn75 = false;
                nextWarn90 = false;
                nextSlaPausedAt = null;
                nextPreviousStatus = null;
                nextCompletionReport = null;
                nextEscalationHandlerId = null;
                nextResolvedAt = null;
                nextFirstBreachedAt = null;
                nextFinalBreachAt = null;
                nextSlaOutcome = null;
                nextEscalationLevel = 0;
                nextWardHeadId = null;
                nextWardReviewNote = null;
                nextAssignedOfficerId = null;
                nextAssignedAt = null;
                nextUnassignedQueue = true;
                nextReopenedAt = now;
            }
        }

        if (targetStatus != ComplaintStatus.ESCALATED && targetStatus != ComplaintStatus.AWAITING_INFO) {
            nextStatusBeforeEscalation = null;
        }

        int updatedRows = complaintRepository.transitionStateAtomically(
                complaint.getId(),
                currentStatus.name(),
                complaint.getVersion(),
                complaint.getEscalationLevel(),
                complaint.getSlaCycle() != null ? complaint.getSlaCycle() : 1,
                targetStatus.name(),
                nextPreviousStatus != null ? nextPreviousStatus.name() : null,
                nextStatusBeforeEscalation != null ? nextStatusBeforeEscalation.name() : null,
                nextPriority.name(),
                nextWardHeadId,
                nextWardReviewNote,
                nextAssignedOfficerId,
                nextAssignedAt,
                nextEscalationHandlerId,
                nextCompletionReport,
                nextUnassignedQueue,
                nextNeedsReassignment,
                nextSlaWindowSeconds,
                nextSlaDueAt,
                nextSlaPausedAt,
                nextPausedDurationSeconds,
                nextWarn75,
                nextWarn90,
                nextSlaCycle,
                nextFirstBreachedAt,
                nextFinalBreachAt,
                nextSlaOutcome != null ? nextSlaOutcome.name() : null,
                nextPublicSlaFlagged,
                nextReopenedAt,
                nextResolvedAt,
                nextClosedAt,
                nextEscalationLevel,
                now
        );

        if (updatedRows == 0) {
            throw new ConflictException(
                    "Complaint state or version changed concurrently. Refresh and retry.");
        }

        // Internal transitions hidden from citizen timeline
        boolean effectiveInternal = command.isInternalRemark()
                || command.getEvent() == ComplaintEvent.COMPLETE_WORK
                || command.getEvent() == ComplaintEvent.FORWARD_TO_HEAD
                || command.getEvent() == ComplaintEvent.RETURN_FOR_REWORK
                || (command.getEvent() == ComplaintEvent.ASSIGN && targetStatus == ComplaintStatus.WARD_ASSIGNED);

        String historyRemarks = normalizedRemarks.isBlank()
                ? (!normalizedReport.isBlank() ? normalizedReport : defaultHistoryRemark(command.getEvent()))
                : normalizedRemarks;

        historyService.recordTransition(
                complaint.getId(),
                currentStatus,
                targetStatus,
                command.getActor().isSystemActor() ? null : command.getActor().getUserId(),
                command.getActor().roleTitle(),
                effectiveInternal,
                historyRemarks,
                now
        );

        return new TransitionResult(currentStatus, targetStatus, complaint.getVersion() + 1, now);
    }

    /**
     * Computes allowed UI/API actions and blocked reasons for the given actor using TRANSITION_TABLE.
     */
    public AllowedActionsSummary computeAllowedActions(
            Complaint targetOrRoot,
            Complaint effectiveRoot,
            ActorContext actor,
            boolean hasAfterPhoto) {
        if (effectiveRoot == null || actor == null) {
            return new AllowedActionsSummary(List.of(), Map.of());
        }

        boolean isChildComplaint = targetOrRoot != null && targetOrRoot.getParentComplaintId() != null;
        if (isChildComplaint && actor.getRole() != Role.CITIZEN) {
            return new AllowedActionsSummary(List.of(), Map.of());
        }

        Set<ComplaintAction> allowed = new LinkedHashSet<>();
        Map<ComplaintAction, String> blocked = new LinkedHashMap<>();

        ComplaintStatus currentStatus = effectiveRoot.getStatus();
        boolean hasReport = effectiveRoot.getCompletionReport() != null
                && !effectiveRoot.getCompletionReport().isBlank();

        for (TransitionRule rule : TRANSITION_TABLE) {
            if (rule.getFromStatus() != currentStatus) {
                continue;
            }
            if (!isActorPermitted(effectiveRoot, rule.getAllowedActors(), actor)) {
                continue;
            }
            switch (rule.getEvent()) {
                case ASSIGN -> {
                    if (effectiveRoot.getAssignedOfficerId() == null) {
                        allowed.add(ComplaintAction.ASSIGN);
                    }
                }
                case REASSIGN -> {
                    if (effectiveRoot.getAssignedOfficerId() != null || effectiveRoot.getWardHeadId() != null) {
                        allowed.add(ComplaintAction.REASSIGN);
                    }
                }
                case ACCEPT -> {
                    if (effectiveRoot.getAssignedOfficerId() != null
                            && effectiveRoot.getStatusBeforeEscalation() != ComplaintStatus.AWAITING_REVIEW
                            && effectiveRoot.getStatusBeforeEscalation() != ComplaintStatus.AWAITING_WARD_REVIEW) {
                        allowed.add(ComplaintAction.ACCEPT);
                    }
                }
                case COMPLETE_WORK -> {
                    boolean canCompleteFromEscalated = currentStatus == ComplaintStatus.ESCALATED
                            && effectiveRoot.getAssignedOfficerId() != null
                            && effectiveRoot.getStatusBeforeEscalation() != ComplaintStatus.AWAITING_REVIEW
                            && effectiveRoot.getStatusBeforeEscalation() != ComplaintStatus.AWAITING_WARD_REVIEW
                            && effectiveRoot.getStatusBeforeEscalation() != ComplaintStatus.SUBMITTED
                            && effectiveRoot.getStatusBeforeEscalation() != ComplaintStatus.WARD_ASSIGNED
                            && effectiveRoot.getStatusBeforeEscalation() != ComplaintStatus.REOPENED;
                    if (currentStatus == ComplaintStatus.IN_PROGRESS || canCompleteFromEscalated) {
                        if (!hasAfterPhoto) {
                            blocked.put(ComplaintAction.COMPLETE_WORK, "MISSING_AFTER_PHOTO");
                        } else {
                            allowed.add(ComplaintAction.COMPLETE_WORK);
                        }
                    }
                }
                case FORWARD_TO_HEAD -> {
                    boolean forwardEligibleFromEscalated = currentStatus == ComplaintStatus.ESCALATED
                            && (effectiveRoot.getStatusBeforeEscalation() == ComplaintStatus.AWAITING_WARD_REVIEW
                                || (effectiveRoot.getStatusBeforeEscalation() == null && (hasAfterPhoto || hasReport)));
                    if (currentStatus == ComplaintStatus.AWAITING_WARD_REVIEW || forwardEligibleFromEscalated) {
                        if (!hasAfterPhoto) {
                            blocked.put(ComplaintAction.FORWARD_TO_HEAD, "MISSING_AFTER_PHOTO");
                        } else if (!hasReport) {
                            blocked.put(ComplaintAction.FORWARD_TO_HEAD, "MISSING_REPORT");
                        } else {
                            allowed.add(ComplaintAction.FORWARD_TO_HEAD);
                        }
                    }
                }
                case APPROVE_RESOLUTION -> {
                    if (!hasAfterPhoto) {
                        blocked.put(ComplaintAction.APPROVE_RESOLUTION, "MISSING_AFTER_PHOTO");
                    } else if (!hasReport) {
                        blocked.put(ComplaintAction.APPROVE_RESOLUTION, "MISSING_REPORT");
                    } else {
                        allowed.add(ComplaintAction.APPROVE_RESOLUTION);
                    }
                }
                case RETURN_FOR_REWORK -> {
                    boolean reworkEligibleFromEscalated = currentStatus == ComplaintStatus.ESCALATED
                            && (effectiveRoot.getStatusBeforeEscalation() == ComplaintStatus.AWAITING_REVIEW
                                || effectiveRoot.getStatusBeforeEscalation() == ComplaintStatus.AWAITING_WARD_REVIEW
                                || (effectiveRoot.getStatusBeforeEscalation() == null && (hasAfterPhoto || hasReport)));
                    if (currentStatus == ComplaintStatus.AWAITING_REVIEW
                            || currentStatus == ComplaintStatus.AWAITING_WARD_REVIEW
                            || reworkEligibleFromEscalated) {
                        allowed.add(ComplaintAction.RETURN_FOR_REWORK);
                    }
                }
                case SEND_INFO_REQUEST -> allowed.add(ComplaintAction.SEND_INFO_REQUEST);
                case REJECT -> allowed.add(ComplaintAction.REJECT);
                case CITIZEN_REPLY -> allowed.add(ComplaintAction.REPLY_TO_INFO_REQUEST);
                case ESCALATE, CLOSE, REOPEN -> {
                    // System-driven or future citizen close/reopen flows
                }
            }
        }

        boolean isOpenNonTerminal = currentStatus != ComplaintStatus.RESOLVED
                && currentStatus != ComplaintStatus.CLOSED
                && currentStatus != ComplaintStatus.REJECTED;

        boolean canCitizenComment = !actor.isSystemActor()
                && actor.getRole() == Role.CITIZEN
                && (isOwnerCitizen(effectiveRoot, actor) || actor.isLinkedCitizen())
                && isOpenNonTerminal;
        if (canCitizenComment) {
            allowed.add(ComplaintAction.COMMENT);
        }

        if (!isChildComplaint && !actor.isSystemActor() && actor.getRole() == Role.OFFICER) {
            if (isAssignedFieldOfficer(effectiveRoot, actor)) {
                if (isOpenNonTerminal
                        && currentStatus != ComplaintStatus.AWAITING_REVIEW
                        && currentStatus != ComplaintStatus.AWAITING_WARD_REVIEW
                        && effectiveRoot.getStatusBeforeEscalation() != ComplaintStatus.AWAITING_REVIEW
                        && effectiveRoot.getStatusBeforeEscalation() != ComplaintStatus.AWAITING_WARD_REVIEW) {
                    allowed.add(ComplaintAction.UPLOAD_AFTER_PHOTO);
                    allowed.add(ComplaintAction.FLAG_NEEDS_INFO);
                } else if (isOpenNonTerminal
                        && currentStatus != ComplaintStatus.AWAITING_REVIEW
                        && currentStatus != ComplaintStatus.AWAITING_WARD_REVIEW) {
                    allowed.add(ComplaintAction.FLAG_NEEDS_INFO);
                }
                allowed.add(ComplaintAction.ADD_INTERNAL_NOTE);
            } else if (isSectionSupervisorInWard(effectiveRoot, actor)) {
                allowed.add(ComplaintAction.ADD_INTERNAL_NOTE);
            } else if (isDepartmentHeadOrEscalatedL3(effectiveRoot, actor)) {
                allowed.add(ComplaintAction.ADD_INTERNAL_NOTE);
                if (isOpenNonTerminal) {
                    allowed.add(ComplaintAction.PUBLISH_UPDATE);
                }
            }
        }

        return new AllowedActionsSummary(List.copyOf(allowed), Collections.unmodifiableMap(blocked));
    }

    private boolean isActorPermitted(Complaint complaint, AllowedActors allowed, ActorContext actor) {
        if (actor == null) {
            return false;
        }
        return switch (allowed) {
            case SYSTEM -> actor.isSystemActor();
            case CITIZEN_OWNER, CITIZEN_OWNER_PHASE8_SYSTEM -> !actor.isSystemActor() && isOwnerCitizen(complaint, actor);
            case CITIZEN_OWNER_OR_LINKED -> !actor.isSystemActor()
                    && actor.getRole() == Role.CITIZEN
                    && (Objects.equals(complaint.getCitizenId(), actor.getUserId()) || actor.isLinkedCitizen());
            case ASSIGNED_FIELD_OFFICER -> !actor.isSystemActor() && isAssignedFieldOfficer(complaint, actor);
            case HEAD_OR_L3_IF_ESCALATED -> actor.isSystemActor() || isDepartmentHeadOrEscalatedL3(complaint, actor);
            case HEAD_OR_L3_ESCALATED_OR_BREAK_GLASS -> actor.isSystemActor()
                    || isDepartmentHeadOrEscalatedL3(complaint, actor)
                    || isBreakGlassSuperAdmin(complaint, actor);
            case WARD_HEAD_OR_HEAD_OR_L3_ESCALATED -> actor.isSystemActor()
                    || isSectionSupervisorInWard(complaint, actor)
                    || isDepartmentHeadOrEscalatedL3(complaint, actor);
            case WARD_HEAD_OR_HEAD_OR_L3_OR_BREAK_GLASS -> actor.isSystemActor()
                    || isSectionSupervisorInWard(complaint, actor)
                    || isDepartmentHeadOrEscalatedL3(complaint, actor)
                    || isBreakGlassSuperAdmin(complaint, actor);
            case REASSIGN_ELIGIBLE -> actor.isSystemActor()
                    || isDepartmentHeadOrEscalatedL3(complaint, actor)
                    || isSectionSupervisorInWard(complaint, actor);
        };
    }

    private void verifyActorPermission(Complaint complaint,
                                       AllowedActors allowed,
                                       ActorContext actor,
                                       ComplaintEvent event) {
        if (actor == null) {
            throw new AccessDeniedException("Actor context is required");
        }
        if (!isActorPermitted(complaint, allowed, actor)) {
            if (!actor.isSystemActor() && actor.getRole() == Role.ADMIN && event != ComplaintEvent.ASSIGN) {
                throw new AccessDeniedException("Super Admin is read-only on complaint workflow operations.");
            }
            if (!actor.isSystemActor()
                    && actor.getRole() == Role.OFFICER
                    && Integer.valueOf(3).equals(actor.getOfficerLevel())
                    && !Integer.valueOf(3).equals(complaint.getEscalationLevel())) {
                throw new AccessDeniedException("Municipal Commissioner is read-only unless complaint is escalated to Level 3.");
            }
            String message = switch (allowed) {
                case SYSTEM -> "Only system workflows may execute this transition";
                case CITIZEN_OWNER -> "Only complaint owner may execute this transition";
                case CITIZEN_OWNER_PHASE8_SYSTEM -> "Only complaint owner may close complaint directly (Phase 8 auto-close not yet enabled)";
                case CITIZEN_OWNER_OR_LINKED -> "Only complaint owner or linked reporter may reply";
                case ASSIGNED_FIELD_OFFICER -> "Only the assigned Field Officer may execute this action";
                case HEAD_OR_L3_IF_ESCALATED -> "Department Head in scope (or Commissioner on Level 3 escalated ticket) is required";
                case HEAD_OR_L3_ESCALATED_OR_BREAK_GLASS -> "Department Head, Level 3 escalated Commissioner, or break-glass Super Admin (when dept has no active head) is required";
                case WARD_HEAD_OR_HEAD_OR_L3_ESCALATED -> "Ward Head, Department Head, or Level 3 escalated Commissioner is required";
                case WARD_HEAD_OR_HEAD_OR_L3_OR_BREAK_GLASS -> "Ward Head, Department Head, Level 3 escalated Commissioner, or break-glass Super Admin is required";
                case REASSIGN_ELIGIBLE -> "Department Head, Ward Head, or Level 3 escalated Commissioner is required";
            };
            throw new AccessDeniedException(message);
        }
    }

    private boolean isOwnerCitizen(Complaint complaint, ActorContext actor) {
        return !actor.isSystemActor()
                && actor.getRole() == Role.CITIZEN
                && Objects.equals(complaint.getCitizenId(), actor.getUserId());
    }

    private boolean isAssignedFieldOfficer(Complaint complaint, ActorContext actor) {
        return actor.getRole() == Role.OFFICER
                && Objects.equals(actor.getOfficerLevel(), 0)
                && actor.getOfficerId() != null
                && Objects.equals(complaint.getAssignedOfficerId(), actor.getOfficerId());
    }

    private boolean isSectionSupervisorInWard(Complaint complaint, ActorContext actor) {
        if (actor.getRole() != Role.OFFICER
                || !Objects.equals(actor.getOfficerLevel(), 1)
                || !Objects.equals(actor.getDepartmentId(), complaint.getDepartmentId())) {
            return false;
        }
        if (complaint.getWardHeadId() != null) {
            return actor.getOfficerId() != null
                    && Objects.equals(complaint.getWardHeadId(), actor.getOfficerId());
        }
        return Objects.equals(actor.getWardId(), complaint.getWardId());
    }

    private boolean isDepartmentHeadOrEscalatedL3(Complaint complaint, ActorContext actor) {
        if (actor.getRole() != Role.OFFICER || actor.getOfficerLevel() == null) {
            return false;
        }
        int lvl = actor.getOfficerLevel();
        if (lvl == 2) {
            return Objects.equals(actor.getDepartmentId(), complaint.getDepartmentId());
        }
        if (lvl >= 3) {
            return Integer.valueOf(3).equals(complaint.getEscalationLevel());
        }
        return false;
    }

    private boolean isBreakGlassSuperAdmin(Complaint complaint, ActorContext actor) {
        if (actor.getRole() != Role.ADMIN) {
            return false;
        }
        return officerRepository.findActiveDeptHeads(complaint.getDepartmentId()).isEmpty();
    }

    private String defaultHistoryRemark(ComplaintEvent event) {
        return switch (event) {
            case ASSIGN -> "Complaint assigned to Field Officer";
            case REASSIGN -> "Complaint reassigned to Field Officer";
            case ACCEPT -> "Accepted for active field resolution";
            case COMPLETE_WORK -> "Field work completed and submitted for review";
            case FORWARD_TO_HEAD -> "Ward Head verified field visit and updated Department Head";
            case SEND_INFO_REQUEST -> "Requested additional clarification from citizen";
            case CITIZEN_REPLY -> "Citizen replied to clarification request";
            case APPROVE_RESOLUTION -> "Resolution reviewed and approved";
            case RETURN_FOR_REWORK -> "Returned to Field Officer for follow-up work";
            case REJECT -> "Complaint rejected";
            case ESCALATE -> "Complaint escalated due to SLA breach";
            case CLOSE -> "Complaint closed";
            case REOPEN -> "Complaint reopened";
        };
    }

    /**
     * Generates the canonical Markdown specification + Mermaid stateDiagram-v2 directly from TRANSITION_TABLE
     * so documentation and runtime enforcement can never drift out of sync.
     */
    public static String renderMarkdownDocument() {
        List<ComplaintStatus> infoOriginStatuses = TRANSITION_TABLE.stream()
                .filter(r -> r.getEvent() == ComplaintEvent.SEND_INFO_REQUEST)
                .map(TransitionRule::getFromStatus)
                .distinct()
                .toList();
        String joinedInfoOrigins = String.join(", ", infoOriginStatuses.stream().map(Enum::name).toList());

        StringBuilder sb = new StringBuilder();
        sb.append("# Complaint Lifecycle State Machine\n\n");
        sb.append("> Auto-generated directly from `ComplaintStateMachine.TRANSITION_TABLE`. Do not hand-edit; run `StateMachineConsistencyTest` to verify sync.\n\n");
        sb.append("Terminal statuses: `CLOSED`, `REJECTED` (no outgoing transitions).\n\n");
        sb.append("## Transition Matrix\n\n");
        sb.append("| From | Event | To | Allowed Actors | Remarks Required | Preconditions | Side Effects |\n");
        sb.append("| --- | --- | --- | --- | --- | --- | --- |\n");
        for (TransitionRule rule : TRANSITION_TABLE) {
            String toCell = (rule.getFromStatus() == ComplaintStatus.AWAITING_INFO
                    && rule.getEvent() == ComplaintEvent.CITIZEN_REPLY)
                    ? "`previous_status` (" + joinedInfoOrigins + ")"
                    : "`" + rule.getToStatus() + "`";
            sb.append("| `").append(rule.getFromStatus()).append("`")
              .append(" | `").append(rule.getEvent()).append("`")
              .append(" | ").append(toCell)
              .append(" | ").append(rule.getAllowedActors().label())
              .append(" | ").append(rule.isRequiresRemarks() ? "Yes" : "No")
              .append(" | ").append(rule.getPreconditions())
              .append(" | ").append(rule.getSideEffects())
              .append(" |\n");
        }
        sb.append("\n## State Diagram\n\n");
        sb.append("```mermaid\n");
        sb.append("stateDiagram-v2\n");
        sb.append("    [*] --> SUBMITTED: Citizen submits root complaint\n");
        if (!infoOriginStatuses.isEmpty()) {
            sb.append("    state restore_previous_status <<choice>>\n");
        }
        for (TransitionRule rule : TRANSITION_TABLE) {
            if (rule.getFromStatus() == ComplaintStatus.AWAITING_INFO
                    && rule.getEvent() == ComplaintEvent.CITIZEN_REPLY) {
                sb.append("    AWAITING_INFO --> restore_previous_status: CITIZEN_REPLY (restore previous_status)\n");
                for (ComplaintStatus origin : infoOriginStatuses) {
                    sb.append("    restore_previous_status --> ").append(origin)
                      .append(": previous_status = ").append(origin).append("\n");
                }
            } else {
                sb.append("    ").append(rule.getFromStatus())
                  .append(" --> ").append(rule.getToStatus())
                  .append(": ").append(rule.getEvent()).append("\n");
            }
        }
        sb.append("    CLOSED --> [*]\n");
        sb.append("    REJECTED --> [*]\n");
        sb.append("```\n");
        return sb.toString();
    }
}
