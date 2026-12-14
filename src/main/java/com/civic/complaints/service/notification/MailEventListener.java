package com.civic.complaints.service.notification;

import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Map;

@Component
@RequiredArgsConstructor
public class MailEventListener {

    private final EmailService emailService;

    @Async("otpMailExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onOtpEmail(MailEvents.OtpEmailEvent event) {
        emailService.deliver(NotificationPayload.builder()
                .userId(event.userId())
                .recipient(event.recipient())
                .language(event.language())
                .template(event.template())
                .variables(Map.of(
                        "otp", event.otp(),
                        "recipientName", event.recipientName() != null ? event.recipientName() : ""
                ))
                .build());
    }

    @Async("notificationMailExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onNotificationEmail(MailEvents.NotificationEmailEvent event) {
        emailService.deliver(NotificationPayload.builder()
                .userId(event.userId())
                .complaintId(event.complaintId())
                .recipient(event.recipient())
                .language(event.language())
                .template(event.template())
                .variables(event.variables())
                .build());
    }
}
