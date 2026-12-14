package com.civic.complaints.service.notification;

import com.civic.complaints.config.AppMailProperties;
import com.civic.complaints.entity.NotificationChannelType;
import com.civic.complaints.entity.NotificationStatus;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

@Service
@RequiredArgsConstructor
@Slf4j
public class EmailService implements NotificationChannel {

    private static final Duration AUTH_PAUSE_DURATION = Duration.ofMinutes(10);
    private static final Set<String> RESERVED_EXACT_DOMAINS = Set.of(
            "example.com", "example.org", "example.net"
    );
    private static final List<String> RESERVED_SUFFIXES = List.of(
            ".invalid", ".test", ".localhost", ".example"
    );

    private final JavaMailSender mailSender;
    private final MailTemplateRenderer templateRenderer;
    private final AppMailProperties mailProperties;
    private final NotificationAttemptRecorder attemptRecorder;
    private final Environment environment;
    private final Clock clock;

    private final AtomicReference<Instant> authPausedUntil = new AtomicReference<>(null);
    private volatile LocalDate currentCounterDate = LocalDate.now(ZoneOffset.UTC);
    private final AtomicInteger dailySentCount = new AtomicInteger(0);
    private final Map<String, Deque<Instant>> recipientWindows = new ConcurrentHashMap<>();

    @Override
    public NotificationChannelType getChannelType() {
        return NotificationChannelType.EMAIL;
    }

    @Override
    public void deliver(NotificationPayload payload) {
        String intendedRecipient = HeaderSanitizer.stripCrlf(payload.recipient());
        String maskedRecipient = maskEmail(intendedRecipient);

        if (intendedRecipient.isBlank() || !intendedRecipient.contains("@")) {
            attemptRecorder.record(payload.userId(), payload.complaintId(), NotificationChannelType.EMAIL,
                    payload.template(), NotificationStatus.SKIPPED, "INVALID_RECIPIENT");
            logOtpOutcomeIfCritical(payload, maskedRecipient, NotificationStatus.SKIPPED, "INVALID_RECIPIENT");
            return;
        }

        if (mailProperties.isSkipReservedDomains() && isReservedDomain(intendedRecipient)) {
            log.info("[MAIL] Skipped reserved/fake domain recipient for template={}", payload.template().getCode());
            attemptRecorder.record(payload.userId(), payload.complaintId(), NotificationChannelType.EMAIL,
                    payload.template(), NotificationStatus.SKIPPED, "RESERVED_DOMAIN");
            logOtpOutcomeIfCritical(payload, maskedRecipient, NotificationStatus.SKIPPED, "RESERVED_DOMAIN");
            return;
        }

        Instant now = clock.instant();
        Instant pauseDeadline = authPausedUntil.get();
        if (pauseDeadline != null && now.isBefore(pauseDeadline)) {
            attemptRecorder.record(payload.userId(), payload.complaintId(), NotificationChannelType.EMAIL,
                    payload.template(), NotificationStatus.SKIPPED, "AUTH_PAUSED");
            logOtpOutcomeIfCritical(payload, maskedRecipient, NotificationStatus.SKIPPED, "AUTH_PAUSED");
            return;
        }

        rolloverDailyCounterIfNeeded(now);
        if (!payload.criticalAuth() && dailySentCount.get() >= mailProperties.getDailyCap()) {
            log.warn("[MAIL] Daily cap ({}) reached; dropping non-critical template={}",
                    mailProperties.getDailyCap(), payload.template().getCode());
            attemptRecorder.record(payload.userId(), payload.complaintId(), NotificationChannelType.EMAIL,
                    payload.template(), NotificationStatus.SKIPPED, "DAILY_CAP_REACHED");
            return;
        }

        String normalizedRecipient = intendedRecipient.toLowerCase(Locale.ROOT);
        if (!payload.criticalAuth() && isRecipientRateLimited(normalizedRecipient, now)) {
            log.warn("[MAIL] Per-recipient hourly limit ({}) reached; skipping template={}",
                    mailProperties.getRecipientHourlyCap(), payload.template().getCode());
            attemptRecorder.record(payload.userId(), payload.complaintId(), NotificationChannelType.EMAIL,
                    payload.template(), NotificationStatus.SKIPPED, "RECIPIENT_RATE_LIMITED");
            return;
        }

        boolean isDev = Arrays.asList(environment.getActiveProfiles()).contains("dev");
        boolean isProd = Arrays.asList(environment.getActiveProfiles()).contains("prod");
        String redirectTarget = HeaderSanitizer.stripCrlf(mailProperties.getRedirectTo());
        boolean redirectActive = isDev && !isProd && mailProperties.isRedirectEnabled() && !redirectTarget.isBlank();
        String finalTo = redirectActive ? redirectTarget : intendedRecipient;
        String redirectNoteForBody = redirectActive ? intendedRecipient : null;

        MailTemplateRenderer.RenderedEmail rendered = templateRenderer.render(
                payload.template(),
                payload.language(),
                payload.variables() != null ? payload.variables() : Map.of(),
                redirectNoteForBody
        );

        int maxAttempts = Math.max(1, mailProperties.getRetryMaxAttempts());
        long baseDelayMs = Math.max(1L, mailProperties.getRetryBaseDelayMs());

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                MimeMessage message = buildMimeMessage(finalTo, rendered, redirectActive ? intendedRecipient : null);
                mailSender.send(message);

                dailySentCount.incrementAndGet();
                recordRecipientSend(normalizedRecipient, clock.instant());
                attemptRecorder.record(payload.userId(), payload.complaintId(), NotificationChannelType.EMAIL,
                        payload.template(), NotificationStatus.SENT, null);
                logOtpOutcomeIfCritical(payload, maskedRecipient, NotificationStatus.SENT, null);
                return;
            } catch (Exception ex) {
                if (isAuthenticationFailure(ex)) {
                    Instant nextAllowed = clock.instant().plus(AUTH_PAUSE_DURATION);
                    Instant prev = authPausedUntil.getAndSet(nextAllowed);
                    if (prev == null || clock.instant().isAfter(prev)) {
                        log.error("[MAIL] SMTP authentication rejected (535/534). Pausing outgoing mail for 10 minutes to protect the Gmail account.");
                    }
                    String authCode = extractSmtpFailureCode(ex, "SMTP_AUTH_535_534");
                    attemptRecorder.record(payload.userId(), payload.complaintId(), NotificationChannelType.EMAIL,
                            payload.template(), NotificationStatus.FAILED, authCode);
                    logOtpOutcomeIfCritical(payload, maskedRecipient, NotificationStatus.FAILED, authCode);
                    return;
                }

                if (attempt < maxAttempts) {
                    long backoffMs = baseDelayMs * (1L << (attempt - 1));
                    log.warn("[MAIL] Transient SMTP failure on attempt {}/{} for template={}; retrying in {} ms",
                            attempt, maxAttempts, payload.template().getCode(), backoffMs);
                    sleepQuietly(backoffMs);
                } else {
                    log.error("[MAIL] Delivery failed after {} attempts for template={} ({})",
                            maxAttempts, payload.template().getCode(), ex.getClass().getSimpleName());
                    attemptRecorder.record(payload.userId(), payload.complaintId(), NotificationChannelType.EMAIL,
                            payload.template(), NotificationStatus.FAILED, "TRANSIENT_DELIVERY_FAILED");
                    logOtpOutcomeIfCritical(payload, maskedRecipient, NotificationStatus.FAILED, "TRANSIENT_DELIVERY_FAILED");
                }
            }
        }
    }

    private void logOtpOutcomeIfCritical(NotificationPayload payload,
                                         String maskedRecipient,
                                         NotificationStatus status,
                                         String reasonOrCode) {
        if (!payload.criticalAuth()) {
            return;
        }
        if (status == NotificationStatus.SENT) {
            log.info("[MAIL OTP] template={} recipient={} outcome=SENT", payload.template().getCode(), maskedRecipient);
        } else if (status == NotificationStatus.SKIPPED) {
            log.warn("[MAIL OTP] template={} recipient={} outcome=SKIPPED reason={}",
                    payload.template().getCode(), maskedRecipient, reasonOrCode);
        } else {
            log.error("[MAIL OTP] template={} recipient={} outcome=FAILED code={}",
                    payload.template().getCode(), maskedRecipient, reasonOrCode);
        }
    }

    private String extractSmtpFailureCode(Throwable ex, String defaultCode) {
        Throwable curr = ex;
        while (curr != null) {
            String msg = curr.getMessage();
            if (msg != null) {
                if (msg.contains("535")) return "535";
                if (msg.contains("534")) return "534";
            }
            curr = curr.getCause();
        }
        return defaultCode;
    }

    public static String maskEmail(String email) {
        if (email == null || email.isBlank() || !email.contains("@")) {
            return "****";
        }
        int at = email.indexOf('@');
        if (at <= 0) {
            return "****";
        }
        return email.charAt(0) + "***" + email.substring(at);
    }

    private MimeMessage buildMimeMessage(String toAddress,
                                         MailTemplateRenderer.RenderedEmail rendered,
                                         String originalRecipientForHeader) throws Exception {
        MimeMessage mimeMessage = mailSender.createMimeMessage();
        MimeMessageHelper helper = new MimeMessageHelper(mimeMessage, true, StandardCharsets.UTF_8.name());

        String safeFrom = HeaderSanitizer.stripCrlf(mailProperties.getFrom());
        if (safeFrom.isBlank()) {
            safeFrom = HeaderSanitizer.stripCrlf(environment.getProperty("spring.mail.username", "noreply@civic.gov"));
        }
        if (safeFrom.isBlank()) {
            safeFrom = "noreply@civic.gov";
        }
        String safeFromName = HeaderSanitizer.stripCrlf(mailProperties.getFromName());
        if (safeFromName.isBlank()) {
            safeFromName = "CivicDesk Municipal Portal";
        }
        helper.setFrom(new InternetAddress(safeFrom, safeFromName, StandardCharsets.UTF_8.name()));
        helper.setTo(HeaderSanitizer.stripCrlf(toAddress));
        helper.setSubject(HeaderSanitizer.stripCrlf(rendered.subject()));
        helper.setText(rendered.textBody(), rendered.htmlBody());

        if (originalRecipientForHeader != null && !originalRecipientForHeader.isBlank()) {
            mimeMessage.setHeader("X-Original-Recipient", HeaderSanitizer.stripCrlf(originalRecipientForHeader));
        }
        return mimeMessage;
    }

    public boolean isReservedDomain(String email) {
        int atIdx = email.lastIndexOf('@');
        if (atIdx < 0 || atIdx == email.length() - 1) {
            return true;
        }
        String domain = email.substring(atIdx + 1).trim().toLowerCase(Locale.ROOT);
        if (mailProperties.getSkipDomains() != null) {
            for (String rawPattern : mailProperties.getSkipDomains()) {
                if (rawPattern == null || rawPattern.isBlank()) {
                    continue;
                }
                String pattern = rawPattern.trim().toLowerCase(Locale.ROOT);
                if (pattern.startsWith(".")) {
                    if (domain.endsWith(pattern)) {
                        return true;
                    }
                } else if (domain.equals(pattern) || domain.endsWith("." + pattern)) {
                    return true;
                }
            }
        }
        if (RESERVED_EXACT_DOMAINS.contains(domain)) {
            return true;
        }
        return RESERVED_SUFFIXES.stream().anyMatch(domain::endsWith);
    }

    public boolean isAuthPaused() {
        Instant pause = authPausedUntil.get();
        return pause != null && clock.instant().isBefore(pause);
    }

    public int getDailySentCount() {
        rolloverDailyCounterIfNeeded(clock.instant());
        return dailySentCount.get();
    }

    private synchronized void rolloverDailyCounterIfNeeded(Instant now) {
        LocalDate today = now.atZone(ZoneOffset.UTC).toLocalDate();
        if (!today.equals(currentCounterDate)) {
            currentCounterDate = today;
            dailySentCount.set(0);
        }
    }

    private boolean isRecipientRateLimited(String normalizedRecipient, Instant now) {
        int limit = mailProperties.getRecipientHourlyCap();
        if (limit <= 0) {
            return false;
        }
        Deque<Instant> timestamps = recipientWindows.computeIfAbsent(normalizedRecipient, k -> new ArrayDeque<>());
        synchronized (timestamps) {
            Instant cutoff = now.minus(Duration.ofHours(1));
            while (!timestamps.isEmpty() && timestamps.peekFirst().isBefore(cutoff)) {
                timestamps.pollFirst();
            }
            return timestamps.size() >= limit;
        }
    }

    private void recordRecipientSend(String normalizedRecipient, Instant now) {
        Deque<Instant> timestamps = recipientWindows.computeIfAbsent(normalizedRecipient, k -> new ArrayDeque<>());
        synchronized (timestamps) {
            timestamps.addLast(now);
        }
    }

    private boolean isAuthenticationFailure(Throwable throwable) {
        Throwable curr = throwable;
        while (curr != null) {
            if (curr instanceof MailAuthenticationException || curr instanceof AuthenticationFailedException) {
                return true;
            }
            String msg = curr.getMessage();
            if (msg != null && (msg.contains("535") || msg.contains("534"))) {
                return true;
            }
            if (curr instanceof MessagingException me && me.getNextException() != null && me.getNextException() != curr) {
                if (isAuthenticationFailure(me.getNextException())) {
                    return true;
                }
            }
            curr = curr.getCause();
        }
        return false;
    }

    private void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }
}
