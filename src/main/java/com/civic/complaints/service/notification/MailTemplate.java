package com.civic.complaints.service.notification;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum MailTemplate {
    SIGNUP_OTP("signup-otp", true, false),
    PASSWORD_RESET_OTP("password-reset-otp", true, false),
    CONTACT_CHANGE_OTP("contact-change-otp", true, false),
    PASSWORD_CHANGED("password-changed", false, false),
    OFFICER_CREATED("officer-created", false, false),
    COMPLAINT_RECEIVED("complaint-received", false, true),
    COMPLAINT_AWAITING_ASSIGNMENT("complaint-awaiting-assignment", false, true),
    COMPLAINT_ASSIGNED("complaint-assigned", false, true),
    WORK_COMPLETED_REVIEW("work-completed-review", false, true),
    DEPARTMENT_UPDATE("department-update", false, true),
    AWAITING_INFO("awaiting-info", false, true),
    RETURNED_FOR_REWORK("returned-for-rework", false, true),
    RESOLVED("resolved", false, true),
    REJECTED("rejected", false, true),
    CLOSED("closed", false, true),
    REOPENED("reopened", false, true),
    DUPLICATE_MERGED("duplicate-merged", false, true),
    SLA_WARNING_75("sla-warning-75", false, true),
    SLA_WARNING_90("sla-warning-90", false, true),
    ESCALATION_HANDLER("escalation-handler", false, true),
    ESCALATION_CITIZEN("escalation-citizen", false, true);

    private final String code;
    private final boolean criticalAuth;
    private final boolean complaintScoped;

    public static MailTemplate fromCode(String code) {
        if (code == null || code.isBlank()) {
            return SIGNUP_OTP;
        }
        String normalized = code.trim().toLowerCase();
        for (MailTemplate t : values()) {
            if (t.code.equals(normalized)) {
                return t;
            }
        }
        throw new IllegalArgumentException("Unknown mail template: " + code);
    }
}
