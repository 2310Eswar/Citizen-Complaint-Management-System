package com.civic.complaints.service.admin;

import com.civic.complaints.repository.OfficerRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Extension hook triggered when an officer is deactivated.
 * Phase 3 persists needs_reassignment=TRUE on open complaints assigned to that officer;
 * Phase 5 complaint routing can listen/extend this cleanly.
 */
public interface OfficerReassignmentHook {
    int onOfficerDeactivated(UUID officerId);

    @Component
    @RequiredArgsConstructor
    @Slf4j
    class DefaultOfficerReassignmentHook implements OfficerReassignmentHook {

        private final OfficerRepository officerRepository;

        @Override
        public int onOfficerDeactivated(UUID officerId) {
            int flagged = officerRepository.flagOpenComplaintsForReassignment(officerId);
            if (flagged > 0) {
                log.info("Flagged {} open complaint(s) for reassignment after deactivation of officerId={}",
                        flagged, officerId);
            }
            return flagged;
        }
    }
}
