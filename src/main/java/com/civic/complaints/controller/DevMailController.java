package com.civic.complaints.controller;

import com.civic.complaints.config.AppMailProperties;
import com.civic.complaints.exception.BusinessException;
import com.civic.complaints.security.UserPrincipal;
import com.civic.complaints.service.notification.MailEvents;
import com.civic.complaints.service.notification.MailTemplate;
import com.civic.complaints.service.notification.MailTemplateRenderer;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import java.nio.charset.StandardCharsets;
import java.util.Map;

@Controller
@Profile("dev")
@RequiredArgsConstructor
public class DevMailController {

    private final MailTemplateRenderer renderer;
    private final AppMailProperties mailProperties;
    private final Environment environment;
    private final ApplicationEventPublisher eventPublisher;

    @GetMapping("/dev/mail-preview")
    @ResponseBody
    public ResponseEntity<String> previewTemplate(
            @RequestParam(defaultValue = "signup-otp") String template,
            @RequestParam(defaultValue = "en") String lang,
            @RequestParam(defaultValue = "html") String format) {
        MailTemplate mailTemplate;
        try {
            mailTemplate = MailTemplate.fromCode(template);
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ex.getMessage());
        }

        String safeLang = "ta".equalsIgnoreCase(lang) ? "ta" : "en";
        Map<String, Object> sampleVars = Map.of(
                "recipientName", "ta".equals(safeLang) ? "அருண்" : "Arun",
                "otp", "123456",
                "ticketNo", "CMP-2026-000042",
                "status", "ESCALATED",
                "roleLabel", "Water Supply",
                "levelLabel", "Level 1"
        );
        MailTemplateRenderer.RenderedEmail rendered = renderer.render(mailTemplate, safeLang, sampleVars, null);

        if ("text".equalsIgnoreCase(format)) {
            return ResponseEntity.ok()
                    .contentType(new MediaType(MediaType.TEXT_PLAIN, StandardCharsets.UTF_8))
                    .body("Subject: " + rendered.subject() + "\n\n" + rendered.textBody());
        }
        return ResponseEntity.ok()
                .contentType(new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8))
                .body(rendered.htmlBody());
    }

    @PostMapping("/api/admin/dev/test-email")
    @PreAuthorize("@accessPolicy.isAdmin()")
    @ResponseBody
    public ResponseEntity<Map<String, String>> sendTestEmail(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestParam(defaultValue = "complaint-received") String template,
            @RequestParam(defaultValue = "en") String lang) {
        MailTemplate mailTemplate;
        try {
            mailTemplate = MailTemplate.fromCode(template);
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ex.getMessage());
        }

        String target = mailProperties.getTestTo();
        if (target == null || target.isBlank()) {
            target = environment.getProperty("spring.mail.username", "");
        }
        if (target == null || target.isBlank()) {
            throw new BusinessException("Configure MAIL_TEST_TO or MAIL_USERNAME before sending a dev test email");
        }

        String safeLang = "ta".equalsIgnoreCase(lang) ? "ta" : "en";
        eventPublisher.publishEvent(new MailEvents.NotificationEmailEvent(
                principal != null ? principal.getId() : null,
                null,
                target.trim(),
                safeLang,
                mailTemplate,
                Map.of(
                        "recipientName", "Admin Verification",
                        "otp", "000000",
                        "ticketNo", "CMP-2026-TEST01",
                        "status", "SUBMITTED",
                        "roleLabel", "Municipal Administration",
                        "levelLabel", "Level 0"
                )
        ));

        return ResponseEntity.accepted().body(Map.of(
                "status", "QUEUED",
                "template", mailTemplate.getCode(),
                "recipient", "****"
        ));
    }
}
