package com.civic.complaints.service;

import com.civic.complaints.exception.BusinessException;
import org.springframework.stereotype.Service;

import java.util.Set;

@Service
public class PasswordPolicyService {

    private static final int MIN_LENGTH = 10;
    private static final int MAX_LENGTH = 128;

    private static final Set<String> COMMON_PASSWORDS = Set.of(
            "password123", "password1234", "1234567890", "123456789012",
            "qwerty1234", "qwertyuiop", "admin12345", "administrator",
            "welcome123", "welcome1234", "letmein123", "iloveyou12",
            "1111111111", "0000000000", "abc1234567", "passw0rd123",
            "changeme123", "citizen123", "officer123", "test123456"
    );

    public void validate(String password) {
        if (password == null || password.length() < MIN_LENGTH || password.length() > MAX_LENGTH) {
            throw new BusinessException("Password must be between " + MIN_LENGTH + " and " + MAX_LENGTH + " characters");
        }
        String normalized = password.trim().toLowerCase();
        if (COMMON_PASSWORDS.contains(normalized)) {
            throw new BusinessException("Password is too common and easily guessed");
        }
        boolean hasLetter = password.chars().anyMatch(Character::isLetter);
        boolean hasDigitOrSymbol = password.chars().anyMatch(c -> Character.isDigit(c) || !Character.isLetterOrDigit(c));
        if (!hasLetter || !hasDigitOrSymbol) {
            throw new BusinessException("Password must contain both letters and at least one number or special character");
        }
    }
}
