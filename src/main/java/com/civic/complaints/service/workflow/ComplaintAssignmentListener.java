package com.civic.complaints.service.workflow;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
@RequiredArgsConstructor
@Slf4j
public class ComplaintAssignmentListener {

    private final ComplaintAssignmentService assignmentService;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onComplaintSubmitted(WorkflowEvents.ComplaintSubmittedEvent event) {
        try {
            assignmentService.autoAssignAfterCommit(event.complaintId());
        } catch (Exception ex) {
            log.warn("[WORKFLOW] Post-commit auto-assignment deferred to sweep for complaintId={}: {}",
                    event.complaintId(), ex.getMessage());
        }
    }
}
