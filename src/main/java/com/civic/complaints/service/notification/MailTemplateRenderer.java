package com.civic.complaints.service.notification;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Component;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

import java.util.Locale;
import java.util.Map;

@Component
@RequiredArgsConstructor
public class MailTemplateRenderer {

    private final TemplateEngine templateEngine;
    private final MessageSource messageSource;

    @Value("${app.public-url:http://localhost:5173}")
    private String appPublicUrl;

    public record RenderedEmail(String subject, String htmlBody, String textBody) {}

    public RenderedEmail render(MailTemplate template, String language, Map<String, Object> variables, String intendedRecipient) {
        Locale locale = "ta".equalsIgnoreCase(language) ? new Locale("ta") : Locale.ENGLISH;

        String prefix = "mail." + template.getCode();
        String ticketNo = HeaderSanitizer.stripCrlf(str(variables.get("ticketNo")));
        String status = HeaderSanitizer.stripCrlf(str(variables.get("status")));
        String roleLabel = HeaderSanitizer.stripCrlf(str(variables.get("roleLabel")));
        String levelLabel = HeaderSanitizer.stripCrlf(str(variables.get("levelLabel")));
        String otp = HeaderSanitizer.stripCrlf(str(variables.get("otp")));
        String recipientName = HeaderSanitizer.stripCrlf(str(variables.get("recipientName")));
        if (recipientName.isEmpty()) {
            recipientName = msg("mail.common.defaultGreetingName", locale);
        }

        // OTP templates NEVER include the OTP code in the email subject
        String subjectRaw = msg(prefix + ".subject", locale, ticketNo, status);
        String subject = HeaderSanitizer.stripCrlf(subjectRaw);

        String baseUrl = (appPublicUrl == null || appPublicUrl.isBlank()) ? "http://localhost:5173" : appPublicUrl.replaceAll("/+$", "");
        String actionUrl = template.isComplaintScoped() && !ticketNo.isEmpty()
                ? baseUrl + "/complaints/" + ticketNo
                : baseUrl + "/login";

        Context ctx = new Context(locale);
        ctx.setVariable("lang", locale.getLanguage());
        ctx.setVariable("brandName", msg("mail.common.brand", locale));
        ctx.setVariable("greeting", msg("mail.common.greeting", locale, recipientName));
        ctx.setVariable("heading", msg(prefix + ".heading", locale, ticketNo, status));
        ctx.setVariable("badge", msg(prefix + ".badge", locale));
        ctx.setVariable("isUrgent", template == MailTemplate.SLA_WARNING_75
                || template == MailTemplate.SLA_WARNING_90
                || template == MailTemplate.ESCALATION_HANDLER
                || template == MailTemplate.ESCALATION_CITIZEN
                || template == MailTemplate.PASSWORD_RESET_OTP);
        ctx.setVariable("leadText", msg(prefix + ".body", locale, ticketNo, status, roleLabel, levelLabel));
        ctx.setVariable("isOtp", template == MailTemplate.SIGNUP_OTP
                || template == MailTemplate.PASSWORD_RESET_OTP
                || template == MailTemplate.CONTACT_CHANGE_OTP);
        ctx.setVariable("otp", otp);
        ctx.setVariable("otpExpiryNote", msg("mail.common.otpExpiry", locale));
        ctx.setVariable("otpIgnoreNote", msg("mail.common.otpIgnore", locale));
        ctx.setVariable("isComplaint", template.isComplaintScoped());
        ctx.setVariable("ticketLabel", msg("mail.common.ticketLabel", locale));
        ctx.setVariable("ticketNo", ticketNo);
        ctx.setVariable("statusLabel", msg("mail.common.statusLabel", locale));
        ctx.setVariable("status", status);
        ctx.setVariable("levelLabelTitle", msg("mail.common.levelLabel", locale));
        ctx.setVariable("levelLabel", levelLabel);
        ctx.setVariable("actionUrl", actionUrl);
        ctx.setVariable("ctaText", msg(prefix + ".cta", locale));
        ctx.setVariable("loginRequiredNote", msg("mail.common.loginRequired", locale));
        ctx.setVariable("isOfficerCreated", template == MailTemplate.OFFICER_CREATED);
        ctx.setVariable("officerNotice", msg("mail.officer-created.notice", locale));
        ctx.setVariable("footerNote", msg("mail.common.footer", locale));
        ctx.setVariable("intendedRecipient", HeaderSanitizer.stripCrlf(intendedRecipient));
        ctx.setVariable("intendedRecipientLabel", msg("mail.common.intendedRecipient", locale));

        String html = templateEngine.process("mail/email", ctx);
        String text = buildPlainText(ctx);
        return new RenderedEmail(subject, html, text);
    }

    private String buildPlainText(Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append(ctx.getVariable("brandName")).append("\n");
        sb.append("========================================\n");
        String intended = (String) ctx.getVariable("intendedRecipient");
        if (intended != null && !intended.isBlank()) {
            sb.append("[").append(ctx.getVariable("intendedRecipientLabel")).append(": ").append(intended).append("]\n\n");
        }
        sb.append(ctx.getVariable("heading")).append("\n\n");
        sb.append(ctx.getVariable("greeting")).append(",\n\n");
        sb.append(ctx.getVariable("leadText")).append("\n\n");

        if (Boolean.TRUE.equals(ctx.getVariable("isOtp"))) {
            sb.append("OTP: ").append(ctx.getVariable("otp")).append("\n");
            sb.append(ctx.getVariable("otpExpiryNote")).append("\n");
            sb.append(ctx.getVariable("otpIgnoreNote")).append("\n\n");
        }
        if (Boolean.TRUE.equals(ctx.getVariable("isOfficerCreated"))) {
            sb.append(ctx.getVariable("officerNotice")).append("\n\n");
        }
        if (Boolean.TRUE.equals(ctx.getVariable("isComplaint"))) {
            sb.append(ctx.getVariable("ticketLabel")).append(": ").append(ctx.getVariable("ticketNo")).append("\n");
            sb.append(ctx.getVariable("statusLabel")).append(": ").append(ctx.getVariable("status")).append("\n");
            String lvl = (String) ctx.getVariable("levelLabel");
            if (lvl != null && !lvl.isBlank()) {
                sb.append(ctx.getVariable("levelLabelTitle")).append(": ").append(lvl).append("\n");
            }
            sb.append(ctx.getVariable("loginRequiredNote")).append("\n\n");
        }
        sb.append(ctx.getVariable("ctaText")).append(": ").append(ctx.getVariable("actionUrl")).append("\n\n");
        sb.append("--\n").append(ctx.getVariable("footerNote")).append("\n");
        return sb.toString();
    }

    private String msg(String key, Locale locale, Object... args) {
        return messageSource.getMessage(key, args, key, locale);
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }
}
