package com.civic.complaints.service.notification;

public final class HeaderSanitizer {

    private HeaderSanitizer() {}

    /**
     * Strips CR, LF, and Unicode line separators so user-supplied values
     * cannot inject extra MIME headers or forged subject lines.
     */
    public static String stripCrlf(String input) {
        if (input == null) {
            return "";
        }
        return input
                .replace("\r", "")
                .replace("\n", "")
                .replace("\u0085", "")
                .replace("\u2028", "")
                .replace("\u2029", "")
                .trim();
    }
}
