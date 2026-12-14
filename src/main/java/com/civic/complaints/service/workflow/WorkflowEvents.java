package com.civic.complaints.service.workflow;

import java.util.UUID;

public final class WorkflowEvents {

    private WorkflowEvents() {}

    public record ComplaintSubmittedEvent(UUID complaintId) {}
}
