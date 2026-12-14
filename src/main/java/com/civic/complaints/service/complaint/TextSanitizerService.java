package com.civic.complaints.service.complaint;

import com.civic.complaints.exception.BusinessException;
import org.springframework.stereotype.Service;

import java.text.Normalizer;
import java.util.regex.Pattern;

@Service
public class TextSanitizerService {

    private static final Pattern SCRIPT_OR_STYLE_BLOCK = Pattern.compile("(?is)<(script|style)[^>]*>.*?</\\1>");
    private static final Pattern HTML_TAG = Pattern.compile("(?is)<[a-zA-Z!/][^>]*>");
    private static final Pattern WHITESPACE_CONTROL = Pattern.compile("[\\r\\n\\t]");
    private static final Pattern OTHER_CONTROL = Pattern.compile("[\\p{Cntrl}]");
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s{2,}");

    public String sanitizePlainText(String raw) {
        if (raw == null) {
            return "";
        }
        String nfc = Normalizer.normalize(raw, Normalizer.Form.NFC);
        String noBlocks = SCRIPT_OR_STYLE_BLOCK.matcher(nfc).replaceAll(" ");
        String noTags = HTML_TAG.matcher(noBlocks).replaceAll("");
        String spacesNormalized = WHITESPACE_CONTROL.matcher(noTags).replaceAll(" ");
        String noControl = OTHER_CONTROL.matcher(spacesNormalized).replaceAll("");
        return MULTI_SPACE.matcher(noControl.trim()).replaceAll(" ");
    }

    public String sanitizeControlCharsOnly(String raw) {
        if (raw == null) {
            return "";
        }
        String nfc = Normalizer.normalize(raw, Normalizer.Form.NFC);
        String spacesNormalized = WHITESPACE_CONTROL.matcher(nfc).replaceAll(" ");
        String noControl = OTHER_CONTROL.matcher(spacesNormalized).replaceAll("");
        return MULTI_SPACE.matcher(noControl.trim()).replaceAll(" ");
    }

    public String sanitizeAndValidateDescription(String raw) {
        String cleaned = sanitizePlainText(raw);
        int codePoints = cleaned.codePointCount(0, cleaned.length());
        if (codePoints < 10 || codePoints > 2000) {
            throw new BusinessException("Description must contain between 10 and 2000 plain-text characters.");
        }
        return cleaned;
    }

    public String sanitizeOriginalFilename(String filename) {
        if (filename == null || filename.isBlank()) {
            return "upload";
        }
        String base = filename.replace('\\', '/');
        int lastSlash = base.lastIndexOf('/');
        if (lastSlash >= 0) {
            base = base.substring(lastSlash + 1);
        }
        String cleaned = base.replaceAll("[^a-zA-Z0-9._-]", "_");
        return cleaned.isBlank() ? "upload" : cleaned.substring(0, Math.min(cleaned.length(), 180));
    }
}
