package com.civic.complaints.service.notification;

import lombok.Builder;

import java.util.Map;
import java.util.UUID;

@Builder
public record NotificationPayload(
        UUID userId,
        UUID complaintId,
        String recipient,
        String language,
        MailTemplate template,
        Map<String, Object> variables
) {
    public boolean criticalAuth() {
        return template != null && template.isCriticalAuth();
    }
}
