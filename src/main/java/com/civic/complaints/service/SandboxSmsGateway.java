package com.civic.complaints.service;

import com.civic.complaints.entity.NotificationChannelType;
import com.civic.complaints.service.notification.NotificationChannel;
import com.civic.complaints.service.notification.NotificationPayload;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * Sandbox SMS gateway adapter that logs only a masked recipient mobile number.
 * Never logs raw OTPs or sensitive credentials.
 */
@Service
@Slf4j
public class SandboxSmsGateway implements SmsGateway, NotificationChannel {

    @Override
    public NotificationChannelType getChannelType() {
        return NotificationChannelType.SMS;
    }

    @Override
    public void deliver(NotificationPayload payload) {
        sendSms(payload.recipient(), "[SMS notification template=" + payload.template().getCode() + "]");
    }

    @Override
    public void sendSms(String mobileNumber, String message) {
        String masked = maskMobile(mobileNumber);
        log.info("[SMS SANDBOX] Dispatched SMS notification to {}", masked);
    }

    public String maskMobile(String mobile) {
        if (mobile == null || mobile.length() < 4) {
            return "****";
        }
        int visible = 4;
        String suffix = mobile.substring(mobile.length() - visible);
        return "*".repeat(mobile.length() - visible) + suffix;
    }
}
