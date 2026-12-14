package com.civic.complaints.service.workflow;

import com.civic.complaints.service.admin.OfficerReassignmentHook;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Replaces the Phase 3 stub hook so deactivating an officer immediately re-routes all open
 * assigned complaints through the authoritative ComplaintAssignmentService & state machine.
 */
@Component
@Primary
@RequiredArgsConstructor
@Slf4j
public class Phase5OfficerReassignmentHook implements OfficerReassignmentHook {

    private final ComplaintAssignmentService assignmentService;

    @Override
    public int onOfficerDeactivated(UUID officerId) {
        int reassigned = assignmentService.reassignOpenComplaintsFromDeactivatedOfficer(officerId);
        if (reassigned > 0) {
            log.info("[WORKFLOW] Re-routed {} open complaint(s) after deactivation of officerId={}",
                    reassigned, officerId);
        }
        return reassigned;
    }
}
