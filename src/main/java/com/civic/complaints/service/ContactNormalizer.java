package com.civic.complaints.service;

import java.util.Locale;

/**
 * Canonical normalization for emails and E.164 mobile numbers across auth, OTP, and profile flows.
 */
public final class ContactNormalizer {

    private ContactNormalizer() {}

    public static String normalizeBlankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    public static String normalizeEmail(String raw) {
        String cleaned = normalizeBlankToNull(raw);
        return cleaned == null ? null : cleaned.toLowerCase(Locale.ROOT);
    }

    public static String normalizeMobile(String raw) {
        String cleaned = normalizeBlankToNull(raw);
        if (cleaned == null) {
            return null;
        }
        String compact = cleaned.replaceAll("[\\s\\-()]", "");
        if (compact.matches("^[6-9]\\d{9}$")) {
            return "+91" + compact;
        }
        if (!compact.startsWith("+") && compact.matches("^[1-9]\\d{7,14}$")) {
            return "+" + compact;
        }
        return compact;
    }

    public static String normalizeIdentifier(String raw) {
        String cleaned = normalizeBlankToNull(raw);
        if (cleaned == null) {
            return "";
        }
        if (cleaned.contains("@")) {
            return normalizeEmail(cleaned);
        }
        return normalizeMobile(cleaned);
    }
}
