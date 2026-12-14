package com.civic.complaints.exception;

import java.util.Collections;
import java.util.Map;

public class ConflictException extends RuntimeException {

    private final Map<String, String> details;

    public ConflictException(String message) {
        super(message);
        this.details = null;
    }

    public ConflictException(String message, Map<String, String> details) {
        super(message);
        this.details = details == null ? null : Collections.unmodifiableMap(details);
    }

    public Map<String, String> getDetails() {
        return details;
    }
}
