package com.civic.complaints.security;

import com.civic.complaints.config.AppSecurityProperties;
import com.civic.complaints.entity.OtpPurpose;
import com.civic.complaints.entity.OtpVerification;
import com.civic.complaints.exception.BusinessException;
import com.civic.complaints.repository.OtpVerificationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class HmacOtpService {

    private static final String HMAC_ALGO = "HmacSHA256";
    private static final int RESEND_COOLDOWN_SECONDS = 60;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final OtpVerificationRepository otpRepository;
    private final AppSecurityProperties securityProperties;
    private final Clock clock;

    /**
     * Generates a 6-digit SecureRandom OTP, hashes with HMAC-SHA256 + per-OTP salt,
     * invalidates any older unverified OTPs for this identifier & purpose, and enforces 60s cooldown if requested.
     */
    @Transactional
    public String generateOtp(String identifier, OtpPurpose purpose, boolean enforceCooldown) {
        String normalizedId = normalizeIdentifier(identifier);
        Instant now = clock.instant();

        if (enforceCooldown) {
            Optional<OtpVerification> latest = otpRepository
                    .findTopByIdentifierAndPurposeOrderByCreatedAtDesc(normalizedId, purpose);
            if (latest.isPresent()) {
                long secondsElapsed = Duration.between(latest.get().getCreatedAt(), now).getSeconds();
                if (secondsElapsed < RESEND_COOLDOWN_SECONDS) {
                    long waitSeconds = RESEND_COOLDOWN_SECONDS - secondsElapsed;
                    throw new BusinessException("Please wait " + waitSeconds + " seconds before requesting a new OTP");
                }
            }
        }

        // Invalidate older pending OTPs
        otpRepository.invalidatePendingOtps(normalizedId, purpose, now);

        int code = SECURE_RANDOM.nextInt(1_000_000);
        String rawOtp = String.format("%06d", code);

        byte[] saltBytes = new byte[16];
        SECURE_RANDOM.nextBytes(saltBytes);
        String salt = HexFormat.of().formatHex(saltBytes);

        String hash = computeHmac(salt + ":" + rawOtp);
        Instant expiresAt = now.plus(Duration.ofMinutes(securityProperties.getOtp().getValidityMinutes()));

        OtpVerification entity = OtpVerification.builder()
                .identifier(normalizedId)
                .otpHash(hash)
                .salt(salt)
                .attempts(0)
                .expiresAt(expiresAt)
                .isVerified(false)
                .purpose(purpose)
                .createdAt(now)
                .build();

        otpRepository.save(entity);
        return rawOtp;
    }

    /**
     * Verifies an OTP using constant-time comparison.
     * Enforces 5-minute expiry and maximum 3 attempts.
     * On 3rd failed attempt or success, the OTP is invalidated.
     */
    @Transactional
    public boolean verifyOtp(String identifier, String rawOtp, OtpPurpose purpose) {
        String normalizedId = normalizeIdentifier(identifier);
        Instant now = clock.instant();

        Optional<OtpVerification> optRecord = otpRepository
                .findTopByIdentifierAndPurposeAndIsVerifiedFalseOrderByCreatedAtDesc(normalizedId, purpose);

        if (optRecord.isEmpty()) {
            return false;
        }

        OtpVerification record = optRecord.get();

        // Check expiry or exhausted attempts
        if (!record.getExpiresAt().isAfter(now) || record.getAttempts() >= securityProperties.getOtp().getMaxAttempts()) {
            return false;
        }

        String candidateHash = computeHmac(record.getSalt() + ":" + rawOtp);
        boolean matches = MessageDigest.isEqual(
                record.getOtpHash().getBytes(StandardCharsets.UTF_8),
                candidateHash.getBytes(StandardCharsets.UTF_8)
        );

        if (matches) {
            record.setVerified(true);
            otpRepository.save(record);
            return true;
        } else {
            int nextAttempts = record.getAttempts() + 1;
            record.setAttempts(nextAttempts);
            if (nextAttempts >= securityProperties.getOtp().getMaxAttempts()) {
                // Invalidate OTP immediately on max attempts
                record.setExpiresAt(now);
            }
            otpRepository.save(record);
            return false;
        }
    }

    public String computeHmac(String data) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGO);
            SecretKeySpec secretKeySpec = new SecretKeySpec(
                    securityProperties.getOtp().getHmacSecret().getBytes(StandardCharsets.UTF_8),
                    HMAC_ALGO
            );
            mac.init(secretKeySpec);
            byte[] rawHmac = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(rawHmac);
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException("Failed to compute OTP HMAC", e);
        }
    }

    public String normalizeIdentifier(String identifier) {
        return com.civic.complaints.service.ContactNormalizer.normalizeIdentifier(identifier);
    }
}
