package com.civic.complaints.service.notification;

import com.civic.complaints.entity.Notification;
import com.civic.complaints.entity.NotificationChannelType;
import com.civic.complaints.entity.NotificationStatus;
import com.civic.complaints.repository.NotificationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class NotificationAttemptRecorder {

    private final NotificationRepository notificationRepository;
    private final Clock clock;

    /**
     * Persists a non-secret audit row for every delivery attempt without ever storing
     * passwords, tokens, or raw OTP codes. Runs in an independent transaction so
     * AFTER_COMMIT async listeners commit cleanly.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(UUID userId,
                       UUID complaintId,
                       NotificationChannelType channel,
                       MailTemplate template,
                       NotificationStatus status,
                       String errorCode) {
        String templateCode = template != null ? template.getCode() : "custom";
        String title = "Notification [" + templateCode + "]";
        String summary = channel.name() + " dispatch status=" + status.name()
                + (errorCode != null ? " code=" + errorCode : "");

        Notification row = Notification.builder()
                .userId(userId)
                .complaintId(complaintId)
                .title(title)
                .message(summary)
                .channel(channel)
                .status(status)
                .errorCode(errorCode)
                .templateName(templateCode)
                .sentAt(clock.instant())
                .build();
        notificationRepository.save(row);
    }
}
