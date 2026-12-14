package com.civic.complaints.service.notification;

import com.civic.complaints.config.AppMailProperties;
import com.civic.complaints.entity.NotificationChannelType;
import com.civic.complaints.entity.NotificationStatus;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.env.Environment;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class EmailServiceUnitTest {

    @Mock
    private JavaMailSender mailSender;

    @Mock
    private MailTemplateRenderer templateRenderer;

    @Mock
    private NotificationAttemptRecorder attemptRecorder;

    @Mock
    private Environment environment;

    private AppMailProperties mailProperties;
    private Clock fixedClock;
    private EmailService emailService;

    @BeforeEach
    void setUp() {
        mailProperties = new AppMailProperties();
        mailProperties.setFrom("noreply@civic.gov");
        mailProperties.setFromName("CivicDesk");
        mailProperties.setDailyCap(2);
        mailProperties.setRecipientHourlyCap(5);
        mailProperties.setRetryMaxAttempts(3);
        mailProperties.setRetryBaseDelayMs(1L);
        mailProperties.setSkipReservedDomains(true);

        fixedClock = Clock.fixed(Instant.parse("2026-11-29T10:00:00Z"), ZoneOffset.UTC);

        lenient().when(environment.getActiveProfiles()).thenReturn(new String[]{"dev"});
        lenient().when(mailSender.createMimeMessage()).thenAnswer(inv -> new MimeMessage(Session.getInstance(new Properties())));
        lenient().when(templateRenderer.render(any(), any(), any(), any())).thenReturn(
                new MailTemplateRenderer.RenderedEmail("Civic Subject", "<p>Body</p>", "Body")
        );

        emailService = new EmailService(mailSender, templateRenderer, mailProperties, attemptRecorder, environment, fixedClock);
    }

    @Test
    @DisplayName("Skips reserved/fake domains without calling SMTP and records SKIPPED")
    void skipsReservedDomains() {
        for (String bad : new String[]{"a@example.com", "b@example.org", "c@foo.invalid", "d@bar.test", "e@dev.localhost"}) {
            emailService.deliver(NotificationPayload.builder()
                    .userId(UUID.randomUUID())
                    .recipient(bad)
                    .language("en")
                    .template(MailTemplate.SIGNUP_OTP)
                    .variables(Map.of("otp", "123456"))
                    .build());
        }

        verify(mailSender, never()).send(any(MimeMessage.class));
        verify(attemptRecorder, times(5)).record(any(), any(), eq(NotificationChannelType.EMAIL),
                eq(MailTemplate.SIGNUP_OTP), eq(NotificationStatus.SKIPPED), eq("RESERVED_DOMAIN"));
    }

    @Test
    @DisplayName("Retries transient SMTP failures up to 3 attempts and succeeds")
    void retriesTransientFailuresAndRecovers() {
        doThrow(new MailSendException("421 Try again later"))
                .doThrow(new MailSendException("Connection reset"))
                .doNothing()
                .when(mailSender).send(any(MimeMessage.class));

        emailService.deliver(NotificationPayload.builder()
                .userId(UUID.randomUUID())
                .recipient("citizen@realdomain.in")
                .language("en")
                .template(MailTemplate.SIGNUP_OTP)
                .variables(Map.of("otp", "654321"))
                .build());

        verify(mailSender, times(3)).send(any(MimeMessage.class));
        verify(attemptRecorder).record(any(), any(), eq(NotificationChannelType.EMAIL),
                eq(MailTemplate.SIGNUP_OTP), eq(NotificationStatus.SENT), isNull());
    }

    @Test
    @DisplayName("Does NOT retry 535/534 authentication failures and pauses sending for 10 minutes")
    void authFailureDoesNotRetryAndPausesSending() {
        doThrow(new MailAuthenticationException("535-5.7.8 Username and Password not accepted"))
                .when(mailSender).send(any(MimeMessage.class));

        emailService.deliver(NotificationPayload.builder()
                .userId(UUID.randomUUID())
                .recipient("citizen@realdomain.in")
                .language("en")
                .template(MailTemplate.SIGNUP_OTP)
                .variables(Map.of("otp", "112233"))
                .build());

        assertTrue(emailService.isAuthPaused(), "Auth pause must activate immediately after 535 failure");
        verify(mailSender, times(1)).send(any(MimeMessage.class));
        verify(attemptRecorder).record(any(), any(), eq(NotificationChannelType.EMAIL),
                eq(MailTemplate.SIGNUP_OTP), eq(NotificationStatus.FAILED), eq("535"));

        // Second send during pause window must be skipped without hitting SMTP
        emailService.deliver(NotificationPayload.builder()
                .userId(UUID.randomUUID())
                .recipient("other@realdomain.in")
                .language("en")
                .template(MailTemplate.PASSWORD_CHANGED)
                .variables(Map.of())
                .build());

        verify(mailSender, times(1)).send(any(MimeMessage.class));
        verify(attemptRecorder).record(any(), any(), eq(NotificationChannelType.EMAIL),
                eq(MailTemplate.PASSWORD_CHANGED), eq(NotificationStatus.SKIPPED), eq("AUTH_PAUSED"));
    }

    @Test
    @DisplayName("Daily cap drops non-critical notifications while keeping OTP and password-reset mail flowing")
    void dailyCapDropsNonCriticalButAllowsOtp() {
        // 2 non-critical sends hit dailyCap=2
        emailService.deliver(NotificationPayload.builder()
                .recipient("a@realdomain.in").language("en").template(MailTemplate.PASSWORD_CHANGED).variables(Map.of()).build());
        emailService.deliver(NotificationPayload.builder()
                .recipient("b@realdomain.in").language("en").template(MailTemplate.OFFICER_CREATED).variables(Map.of()).build());

        // 3rd non-critical send is dropped
        emailService.deliver(NotificationPayload.builder()
                .recipient("c@realdomain.in").language("en").template(MailTemplate.COMPLAINT_RECEIVED).variables(Map.of()).build());

        // Critical OTP send bypasses daily cap
        emailService.deliver(NotificationPayload.builder()
                .recipient("d@realdomain.in").language("en").template(MailTemplate.SIGNUP_OTP).variables(Map.of("otp", "998877")).build());

        verify(attemptRecorder).record(any(), any(), eq(NotificationChannelType.EMAIL),
                eq(MailTemplate.COMPLAINT_RECEIVED), eq(NotificationStatus.SKIPPED), eq("DAILY_CAP_REACHED"));
        verify(attemptRecorder).record(any(), any(), eq(NotificationChannelType.EMAIL),
                eq(MailTemplate.SIGNUP_OTP), eq(NotificationStatus.SENT), isNull());
    }

    @Test
    @DisplayName("Header injection attempts via CR/LF are stripped from MIME subject and headers")
    void headerInjectionNeutralized() throws Exception {
        when(templateRenderer.render(any(), any(), any(), any())).thenReturn(
                new MailTemplateRenderer.RenderedEmail("Hello\r\nBcc: attacker@evil.org\nX-Inject: 1", "<p>Hi</p>", "Hi")
        );

        emailService.deliver(NotificationPayload.builder()
                .recipient("citizen@realdomain.in")
                .language("en")
                .template(MailTemplate.COMPLAINT_RECEIVED)
                .variables(Map.of("ticketNo", "CMP-2026-000001"))
                .build());

        var captor = org.mockito.ArgumentCaptor.forClass(MimeMessage.class);
        verify(mailSender).send(captor.capture());
        MimeMessage sent = captor.getValue();
        assertFalse(sent.getSubject().contains("\r"));
        assertFalse(sent.getSubject().contains("\n"));
        assertNull(sent.getHeader("Bcc"));
        assertNull(sent.getHeader("X-Inject"));
    }

    @Test
    @DisplayName("Redirect off delivers to actual recipient even when redirectTo is populated without redirectEnabled")
    void redirectOffDeliversToActualRecipient() throws Exception {
        mailProperties.setRedirectTo("sink@civic-qa.in");
        mailProperties.setRedirectEnabled(false);

        emailService.deliver(NotificationPayload.builder()
                .recipient("citizen@realdomain.in")
                .language("en")
                .template(MailTemplate.COMPLAINT_RECEIVED)
                .variables(Map.of("ticketNo", "CMP-2026-000002"))
                .build());

        var captor = org.mockito.ArgumentCaptor.forClass(MimeMessage.class);
        verify(mailSender).send(captor.capture());
        MimeMessage sent = captor.getValue();
        assertEquals("citizen@realdomain.in", sent.getAllRecipients()[0].toString());
        assertNull(sent.getHeader("X-Original-Recipient"));
    }

    @Test
    @DisplayName("Dev redirect-to with redirectEnabled=true routes email to target and sets X-Original-Recipient header")
    void devRedirectWithFlagEnabledSetsOriginalRecipientHeader() throws Exception {
        when(environment.getActiveProfiles()).thenReturn(new String[]{"dev"});
        mailProperties.setRedirectTo("sink@civic-qa.in");
        mailProperties.setRedirectEnabled(true);

        emailService.deliver(NotificationPayload.builder()
                .recipient("citizen@realdomain.in")
                .language("en")
                .template(MailTemplate.COMPLAINT_RECEIVED)
                .variables(Map.of("ticketNo", "CMP-2026-000002"))
                .build());

        var captor = org.mockito.ArgumentCaptor.forClass(MimeMessage.class);
        verify(mailSender).send(captor.capture());
        MimeMessage sent = captor.getValue();
        assertEquals("sink@civic-qa.in", sent.getAllRecipients()[0].toString());
        assertEquals("citizen@realdomain.in", sent.getHeader("X-Original-Recipient")[0]);
        verify(templateRenderer).render(any(), any(), any(), eq("citizen@realdomain.in"));
    }

    @Test
    @DisplayName("Configured skipDomains (e.g. demo.com, civic.gov) are skipped without hitting SMTP")
    void demoAndSkipDomainsAreSkipped() {
        emailService.deliver(NotificationPayload.builder()
                .recipient("citizen@demo.com")
                .language("en")
                .template(MailTemplate.SIGNUP_OTP)
                .variables(Map.of("otp", "123456"))
                .build());

        emailService.deliver(NotificationPayload.builder()
                .recipient("officer@civic.gov")
                .language("en")
                .template(MailTemplate.OFFICER_CREATED)
                .variables(Map.of())
                .build());

        verify(mailSender, never()).send(any(MimeMessage.class));
        verify(attemptRecorder, times(2)).record(any(), any(), eq(NotificationChannelType.EMAIL),
                any(), eq(NotificationStatus.SKIPPED), eq("RESERVED_DOMAIN"));
    }
}
