package com.civic.complaints.service;

import com.civic.complaints.config.AppMailProperties;
import com.civic.complaints.entity.NotificationChannelType;
import com.civic.complaints.entity.NotificationStatus;
import com.civic.complaints.entity.OtpPurpose;
import com.civic.complaints.entity.User;
import com.civic.complaints.repository.UserRepository;
import com.civic.complaints.service.notification.MailEvents;
import com.civic.complaints.service.notification.MailTemplate;
import com.civic.complaints.service.notification.NotificationAttemptRecorder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class OtpDispatcher {

    private final SmsGateway smsGateway;
    private final Environment environment;
    private final AppMailProperties mailProperties;
    private final UserRepository userRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final NotificationAttemptRecorder attemptRecorder;

    public void dispatchOtp(String identifier, String otp, OtpPurpose purpose) {
        Optional<User> userOpt = userRepository.findByEmailOrMobile(identifier);
        dispatchOtpInternal(
                userOpt.map(User::getId).orElse(null),
                userOpt.map(User::getPreferredLanguage).orElse("en"),
                userOpt.map(User::getFullName).orElse(null),
                identifier,
                otp,
                purpose
        );
    }

    public void dispatchOtpForUser(User user, String targetContact, String otp, OtpPurpose purpose) {
        dispatchOtpInternal(
                user != null ? user.getId() : null,
                user != null ? user.getPreferredLanguage() : "en",
                user != null ? user.getFullName() : null,
                targetContact,
                otp,
                purpose
        );
    }

    private void dispatchOtpInternal(UUID userId,
                                     String language,
                                     String fullName,
                                     String identifier,
                                     String otp,
                                     OtpPurpose purpose) {
        boolean isDev = Arrays.asList(environment.getActiveProfiles()).contains("dev");
        boolean isProd = Arrays.asList(environment.getActiveProfiles()).contains("prod");

        if (isDev && !isProd && mailProperties.isConsoleOtpLogging()) {
            // Dev-only console log when gmail profile is inactive (OFF by default in gmail, test, and prod)
            log.info("[DEV OTP CONSOLE] Purpose={} | Recipient={} | Code={}", purpose, maskRecipient(identifier), otp);
        }

        MailTemplate template = switch (purpose) {
            case SIGNUP -> MailTemplate.SIGNUP_OTP;
            case CONTACT_CHANGE_EMAIL, CONTACT_CHANGE_MOBILE -> MailTemplate.CONTACT_CHANGE_OTP;
            case PASSWORD_RESET -> MailTemplate.PASSWORD_RESET_OTP;
        };

        if (identifier.contains("@")) {
            eventPublisher.publishEvent(new MailEvents.OtpEmailEvent(
                    userId,
                    identifier,
                    language,
                    fullName,
                    template,
                    otp
            ));
        } else {
            Runnable sendAndRecord = () -> {
                smsGateway.sendSms(identifier, "Your verification code is: " + otp);
                attemptRecorder.record(userId, null, NotificationChannelType.SMS, template, NotificationStatus.SENT, null);
            };
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        sendAndRecord.run();
                    }
                });
            } else {
                sendAndRecord.run();
            }
        }
    }

    private String maskRecipient(String identifier) {
        if (identifier == null || identifier.isBlank()) {
            return "****";
        }
        int atIdx = identifier.indexOf('@');
        if (atIdx > 1) {
            return identifier.charAt(0) + "***" + identifier.substring(atIdx);
        }
        return "****";
    }
}
