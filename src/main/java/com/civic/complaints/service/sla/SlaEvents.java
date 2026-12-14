package com.civic.complaints.service.sla;

import java.time.Instant;
import java.util.UUID;

public final class SlaEvents {

    private SlaEvents() {}

    public record SlaWarningEvent(
            UUID complaintId,
            String ticketNo,
            int thresholdPercent,
            UUID handlerOfficerId,
            UUID supervisorOfficerId,
            Instant slaDueAt
    ) {}

    public record ComplaintEscalatedEvent(
            UUID complaintId,
            String ticketNo,
            int fromLevel,
            int toLevel,
            UUID previousOfficerId,
            UUID newOfficerId,
            Instant dueBefore,
            Instant dueAfter,
            int slaCycle
    ) {}

    public record SlaFinalBreachEvent(
            UUID complaintId,
            String ticketNo,
            UUID handlerOfficerId,
            Instant finalBreachAt
    ) {}
}
