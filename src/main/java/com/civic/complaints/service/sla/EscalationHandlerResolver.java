package com.civic.complaints.service.sla;

import com.civic.complaints.entity.Complaint;
import com.civic.complaints.entity.ComplaintStatus;
import com.civic.complaints.entity.Department;
import com.civic.complaints.entity.Officer;
import com.civic.complaints.repository.DepartmentRepository;
import com.civic.complaints.repository.OfficerRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * Deterministic active-officer resolution chain for Workflow V2 SLA escalations and warnings.
 * - Escalation NEVER overwrites complaints.assigned_officer_id; it sets escalation_handler_id.
 * - Responsible party is derived from status:
 *   SUBMITTED, AWAITING_REVIEW, REOPENED -> Department Head (Level 2) -> escalates to Commissioner (Level 3).
 *   ASSIGNED, IN_PROGRESS -> Field Officer (Level 0) -> optional ward Section Supervisor (Level 1, skip-safe) -> Level 2 -> Level 3.
 */
@Service
@RequiredArgsConstructor
public class EscalationHandlerResolver {

    private final OfficerRepository officerRepository;
    private final DepartmentRepository departmentRepository;

    public record ResolutionOutcome(UUID officerId, int toLevel, String skippedLevels, boolean fallbackUsed) {}

    /**
     * Resolves the target escalation level, handler officerId, and any skipped optional levels.
     * Never selects an inactive user or cross-ward Section Supervisor.
     */
    public ResolutionOutcome resolveNextEscalation(Complaint complaint) {
        UUID deptId = complaint.getDepartmentId();
        UUID wardId = complaint.getWardId();
        int currentLevel = complaint.getEscalationLevel() != null ? complaint.getEscalationLevel() : 0;
        ComplaintStatus status = complaint.getStatus();

        boolean headResponsibleStatus = status == ComplaintStatus.SUBMITTED
                || status == ComplaintStatus.AWAITING_REVIEW
                || status == ComplaintStatus.REOPENED
                || (complaint.getAssignedOfficerId() == null && complaint.getWardHeadId() == null);
        boolean wardHeadResponsibleStatus = status == ComplaintStatus.WARD_ASSIGNED
                || status == ComplaintStatus.AWAITING_WARD_REVIEW
                || (status == ComplaintStatus.ESCALATED
                        && (complaint.getStatusBeforeEscalation() == ComplaintStatus.WARD_ASSIGNED
                            || complaint.getStatusBeforeEscalation() == ComplaintStatus.AWAITING_WARD_REVIEW)
                        && currentLevel < 2);

        int nextTargetLevel;
        List<String> skipped = new ArrayList<>();

        if (headResponsibleStatus) {
            // Responsible party is Department Head (L2); one level up goes straight to Commissioner (L3)
            if (currentLevel < 1) skipped.add("1");
            if (currentLevel < 2) skipped.add("2");
            nextTargetLevel = 3;
        } else if (wardHeadResponsibleStatus) {
            // Responsible party is Ward Head (L1); one level up goes to Department Head (L2)
            if (currentLevel < 1) skipped.add("1");
            nextTargetLevel = 2;
        } else {
            nextTargetLevel = Math.min(3, currentLevel + 1);
        }

        if (nextTargetLevel == 1) {
            // Section Supervisor / Ward Head (L1): prefer explicitly assigned wardHeadId if active, then ward L1
            Optional<UUID> assignedWardHead = resolveActiveWardHead(complaint.getWardHeadId(), deptId);
            if (assignedWardHead.isPresent()) {
                return new ResolutionOutcome(assignedWardHead.get(), 1, null, false);
            }
            if (wardId != null) {
                Optional<UUID> wardSup = officerRepository.findLeastLoadedActiveOfficerInWard(deptId, wardId, 1);
                if (wardSup.isPresent()) {
                    return new ResolutionOutcome(wardSup.get(), 1, null, false);
                }
            }
            skipped.add("1");
            Optional<UUID> head = resolveActiveDepartmentHeadOrLevel2(deptId);
            if (head.isPresent()) {
                return new ResolutionOutcome(head.get(), 2, String.join(",", skipped), false);
            }
            skipped.add("2");
            Optional<UUID> commissioner = officerRepository.findLeastLoadedActiveCommissioner();
            if (commissioner.isPresent()) {
                return new ResolutionOutcome(commissioner.get(), 3, String.join(",", skipped), false);
            }
            return new ResolutionOutcome(null, 2, String.join(",", skipped), true);
        }

        if (nextTargetLevel == 2) {
            Optional<UUID> head = resolveActiveDepartmentHeadOrLevel2(deptId);
            if (head.isPresent()) {
                return new ResolutionOutcome(head.get(), 2, skipped.isEmpty() ? null : String.join(",", skipped), false);
            }
            skipped.add("2");
            Optional<UUID> commissioner = officerRepository.findLeastLoadedActiveCommissioner();
            if (commissioner.isPresent()) {
                return new ResolutionOutcome(commissioner.get(), 3, String.join(",", skipped), false);
            }
            return new ResolutionOutcome(null, 2, String.join(",", skipped), true);
        }

        // Level 3 Commissioner
        Optional<UUID> commissioner = officerRepository.findLeastLoadedActiveCommissioner();
        if (commissioner.isPresent()) {
            return new ResolutionOutcome(commissioner.get(), 3, skipped.isEmpty() ? null : String.join(",", skipped), false);
        }
        // Fallback: retain Dept Head or assigned officer notification if Commissioner absent
        Optional<UUID> fallbackHead = resolveActiveDepartmentHeadOrLevel2(deptId);
        return new ResolutionOutcome(
                fallbackHead.orElse(complaint.getAssignedOfficerId()),
                3,
                skipped.isEmpty() ? null : String.join(",", skipped),
                true
        );
    }

    /**
     * Resolves primary responsible officer for a complaint's SLA warning.
     */
    public Optional<UUID> resolvePrimaryResponsibleOfficer(Complaint complaint) {
        ComplaintStatus status = complaint.getStatus();
        if (status == ComplaintStatus.WARD_ASSIGNED || status == ComplaintStatus.AWAITING_WARD_REVIEW) {
            Optional<UUID> wh = resolveActiveWardHead(complaint.getWardHeadId(), complaint.getDepartmentId());
            if (wh.isPresent()) {
                return wh;
            }
            if (complaint.getWardId() != null) {
                Optional<UUID> wardSup = officerRepository.findLeastLoadedActiveOfficerInWard(
                        complaint.getDepartmentId(), complaint.getWardId(), 1);
                if (wardSup.isPresent()) {
                    return wardSup;
                }
            }
            return resolveActiveDepartmentHeadOrLevel2(complaint.getDepartmentId());
        }
        if (status == ComplaintStatus.SUBMITTED
                || status == ComplaintStatus.AWAITING_REVIEW
                || status == ComplaintStatus.REOPENED
                || complaint.getAssignedOfficerId() == null) {
            return resolveActiveDepartmentHeadOrLevel2(complaint.getDepartmentId());
        }
        return Optional.of(complaint.getAssignedOfficerId());
    }

    private Optional<UUID> resolveActiveWardHead(UUID wardHeadId, UUID deptId) {
        if (wardHeadId == null) {
            return Optional.empty();
        }
        return officerRepository.findById(wardHeadId)
                .filter(o -> o.isActive()
                        && o.getUser() != null
                        && o.getUser().isActive()
                        && Objects.equals(o.getDepartmentId(), deptId))
                .map(Officer::getId);
    }

    public Optional<UUID> resolveActiveDepartmentHead(UUID deptId) {
        return resolveActiveDepartmentHeadOrLevel2(deptId);
    }

    /**
     * Resolves unique active warning recipients for 75% and 90% thresholds:
     * - Always includes primary responsible party + escalationHandler (if already escalated)
     * - Always copies the active Department Head (L2) on every 75% and 90% SLA warning for their department
     * - At 90%, also includes the next escalation tier up
     */
    public Set<UUID> resolveWarningRecipients(Complaint complaint, boolean urgent90) {
        Set<UUID> recipients = new LinkedHashSet<>();
        resolvePrimaryResponsibleOfficer(complaint).ifPresent(recipients::add);
        if (complaint.getEscalationHandlerId() != null) {
            recipients.add(complaint.getEscalationHandlerId());
        }
        resolveActiveDepartmentHeadOrLevel2(complaint.getDepartmentId()).ifPresent(recipients::add);
        if (urgent90) {
            int currentLevel = complaint.getEscalationLevel() != null ? complaint.getEscalationLevel() : 0;
            if (currentLevel < 3) {
                ResolutionOutcome next = resolveNextEscalation(complaint);
                if (next.officerId() != null) {
                    recipients.add(next.officerId());
                }
            }
        }
        return recipients;
    }

    private Optional<UUID> resolveActiveDepartmentHeadOrLevel2(UUID deptId) {
        Optional<Department> deptOpt = departmentRepository.findById(deptId);
        if (deptOpt.isPresent() && deptOpt.get().getHeadOfficerId() != null) {
            Optional<Officer> head = officerRepository.findById(deptOpt.get().getHeadOfficerId());
            if (head.isPresent()
                    && head.get().isActive()
                    && head.get().getUser() != null
                    && head.get().getUser().isActive()
                    && Objects.equals(head.get().getLevel(), 2)
                    && Objects.equals(head.get().getDepartmentId(), deptId)) {
                return Optional.of(head.get().getId());
            }
        }
        return officerRepository.findActiveDeptHead(deptId).map(Officer::getId);
    }
}
