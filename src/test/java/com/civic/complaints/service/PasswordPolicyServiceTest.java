package com.civic.complaints.service;

import com.civic.complaints.exception.BusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PasswordPolicyServiceTest {

    private final PasswordPolicyService policyService = new PasswordPolicyService();

    @Test
    @DisplayName("Rejects short passwords (< 10 chars)")
    void rejectsShortPasswords() {
        assertThrows(BusinessException.class, () -> policyService.validate("Short@123"));
        assertThrows(BusinessException.class, () -> policyService.validate("123456789"));
    }

    @Test
    @DisplayName("Rejects common passwords even if >= 10 chars")
    void rejectsCommonPasswords() {
        assertThrows(BusinessException.class, () -> policyService.validate("password123"));
        assertThrows(BusinessException.class, () -> policyService.validate("Password1234"));
        assertThrows(BusinessException.class, () -> policyService.validate("1234567890"));
        assertThrows(BusinessException.class, () -> policyService.validate("admin12345"));
    }

    @Test
    @DisplayName("Rejects single-class passwords (only letters or only digits)")
    void rejectsWeakCharacterMix() {
        assertThrows(BusinessException.class, () -> policyService.validate("onlylettersonly"));
        assertThrows(BusinessException.class, () -> policyService.validate("987654321012"));
    }

    @Test
    @DisplayName("Accepts strong 10+ character passwords")
    void acceptsStrongPasswords() {
        assertDoesNotThrow(() -> policyService.validate("CivicPortal#2026"));
        assertDoesNotThrow(() -> policyService.validate("SecureCitizen99!"));
    }
}
