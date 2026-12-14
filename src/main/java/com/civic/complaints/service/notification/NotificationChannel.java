package com.civic.complaints.service.notification;

import com.civic.complaints.entity.NotificationChannelType;

public interface NotificationChannel {
    NotificationChannelType getChannelType();
    void deliver(NotificationPayload payload);
}
