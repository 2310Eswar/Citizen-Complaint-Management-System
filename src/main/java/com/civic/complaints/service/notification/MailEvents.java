package com.civic.complaints.service.notification;

import java.util.Map;
import java.util.UUID;

public final class MailEvents {

    private MailEvents() {}

    public record OtpEmailEvent(
            UUID userId,
            String recipient,
            String language,
            String recipientName,
            MailTemplate template,
            String otp
    ) {}

    public record NotificationEmailEvent(
            UUID userId,
            UUID complaintId,
            String recipient,
            String language,
            MailTemplate template,
            Map<String, Object> variables
    ) {}
}
