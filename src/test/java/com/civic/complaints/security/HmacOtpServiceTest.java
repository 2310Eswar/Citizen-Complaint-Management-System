package com.civic.complaints.security;

import com.civic.complaints.config.AppSecurityProperties;
import com.civic.complaints.entity.OtpPurpose;
import com.civic.complaints.entity.OtpVerification;
import com.civic.complaints.exception.BusinessException;
import com.civic.complaints.repository.OtpVerificationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.env.MockEnvironment;

import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class HmacOtpServiceTest {

    @Mock
    private OtpVerificationRepository otpRepository;

    private JwtServiceTest.MutableClock clock;
    private HmacOtpService otpService;

    @BeforeEach
    void setUp() {
        clock = new JwtServiceTest.MutableClock(Instant.parse("2026-11-29T10:00:00Z"));
        AppSecurityProperties props = new AppSecurityProperties(new MockEnvironment());
        props.getOtp().setHmacSecret("test_hmac_secret_key_for_otp_unit_tests");
        props.getOtp().setValidityMinutes(5);
        props.getOtp().setMaxAttempts(3);
        otpService = new HmacOtpService(otpRepository, props, clock);
    }

    @Test
    @DisplayName("OTP is 6 digits, hashed with HMAC-SHA256, and invalidates older pending OTPs")
    void testGenerateOtpHashesAndInvalidatesOld() {
        when(otpRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        String rawOtp = otpService.generateOtp("Citizen@Demo.com", OtpPurpose.SIGNUP, false);

        assertTrue(rawOtp.matches("^\\d{6}$"));
        verify(otpRepository).invalidatePendingOtps(eq("citizen@demo.com"), eq(OtpPurpose.SIGNUP), eq(clock.instant()));

        ArgumentCaptor<OtpVerification> captor = ArgumentCaptor.forClass(OtpVerification.class);
        verify(otpRepository).save(captor.capture());
        OtpVerification saved = captor.getValue();

        assertNotEquals(rawOtp, saved.getOtpHash());
        assertFalse(saved.getOtpHash().contains(rawOtp));
        assertNotNull(saved.getSalt());
        assertEquals(clock.instant().plusSeconds(300), saved.getExpiresAt());
    }

    @Test
    @DisplayName("Expired OTP fails verification after 5 minutes")
    void testOtpExpiry() {
        when(otpRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        String rawOtp = otpService.generateOtp("user@example.com", OtpPurpose.SIGNUP, false);

        ArgumentCaptor<OtpVerification> captor = ArgumentCaptor.forClass(OtpVerification.class);
        verify(otpRepository).save(captor.capture());
        OtpVerification saved = captor.getValue();

        when(otpRepository.findTopByIdentifierAndPurposeAndIsVerifiedFalseOrderByCreatedAtDesc("user@example.com", OtpPurpose.SIGNUP))
                .thenReturn(Optional.of(saved));

        clock.advanceSeconds(301);
        assertFalse(otpService.verifyOtp("user@example.com", rawOtp, OtpPurpose.SIGNUP));
    }

    @Test
    @DisplayName("OTP is invalidated after 3 failed attempts")
    void testAttemptLimitInvalidation() {
        when(otpRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        String rawOtp = otpService.generateOtp("user@example.com", OtpPurpose.SIGNUP, false);

        ArgumentCaptor<OtpVerification> captor = ArgumentCaptor.forClass(OtpVerification.class);
        verify(otpRepository).save(captor.capture());
        OtpVerification saved = captor.getValue();

        when(otpRepository.findTopByIdentifierAndPurposeAndIsVerifiedFalseOrderByCreatedAtDesc("user@example.com", OtpPurpose.SIGNUP))
                .thenReturn(Optional.of(saved));

        String wrongOtp = rawOtp.equals("000000") ? "111111" : "000000";

        assertFalse(otpService.verifyOtp("user@example.com", wrongOtp, OtpPurpose.SIGNUP));
        assertEquals(1, saved.getAttempts());

        assertFalse(otpService.verifyOtp("user@example.com", wrongOtp, OtpPurpose.SIGNUP));
        assertEquals(2, saved.getAttempts());

        assertFalse(otpService.verifyOtp("user@example.com", wrongOtp, OtpPurpose.SIGNUP));
        assertEquals(3, saved.getAttempts());

        // 4th attempt with the RIGHT OTP must fail because max attempts were reached & OTP invalidated
        assertFalse(otpService.verifyOtp("user@example.com", rawOtp, OtpPurpose.SIGNUP));
    }

    @Test
    @DisplayName("Replay of verified OTP fails")
    void testOtpReplayPrevented() {
        when(otpRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        String rawOtp = otpService.generateOtp("user@example.com", OtpPurpose.SIGNUP, false);

        ArgumentCaptor<OtpVerification> captor = ArgumentCaptor.forClass(OtpVerification.class);
        verify(otpRepository).save(captor.capture());
        OtpVerification saved = captor.getValue();

        when(otpRepository.findTopByIdentifierAndPurposeAndIsVerifiedFalseOrderByCreatedAtDesc("user@example.com", OtpPurpose.SIGNUP))
                .thenReturn(Optional.of(saved))
                .thenReturn(Optional.empty()); // Once verified, query for isVerifiedFalse returns empty

        assertTrue(otpService.verifyOtp("user@example.com", rawOtp, OtpPurpose.SIGNUP));
        assertTrue(saved.isVerified());
        assertFalse(otpService.verifyOtp("user@example.com", rawOtp, OtpPurpose.SIGNUP));
    }

    @Test
    @DisplayName("Resend enforces 60-second cooldown")
    void testResendCooldown() {
        OtpVerification recent = OtpVerification.builder()
                .identifier("user@example.com")
                .createdAt(clock.instant().minusSeconds(20))
                .build();

        when(otpRepository.findTopByIdentifierAndPurposeOrderByCreatedAtDesc("user@example.com", OtpPurpose.SIGNUP))
                .thenReturn(Optional.of(recent));

        assertThrows(BusinessException.class, () ->
                otpService.generateOtp("user@example.com", OtpPurpose.SIGNUP, true));

        clock.advanceSeconds(45); // Total 65s elapsed
        when(otpRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        assertDoesNotThrow(() -> otpService.generateOtp("user@example.com", OtpPurpose.SIGNUP, true));
    }
}
