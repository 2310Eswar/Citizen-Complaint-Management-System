package com.civic.complaints.security;

import com.civic.complaints.config.AppSecurityProperties;
import com.civic.complaints.entity.RefreshToken;
import com.civic.complaints.exception.BusinessException;
import com.civic.complaints.repository.RefreshTokenRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class RefreshTokenService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final RefreshTokenRepository refreshTokenRepository;
    private final AppSecurityProperties securityProperties;
    private final Clock clock;

    public record RotationResult(UUID userId, String newRawToken) {}

    @Transactional
    public String createToken(UUID userId) {
        return createTokenInFamily(userId, UUID.randomUUID());
    }

    private String createTokenInFamily(UUID userId, UUID familyId) {
        byte[] randomBytes = new byte[32];
        SECURE_RANDOM.nextBytes(randomBytes);
        String rawToken = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes);
        String hash = hashToken(rawToken);

        Instant now = clock.instant();
        Instant expiresAt = now.plusMillis(securityProperties.getJwt().getRefreshExpirationMs());

        RefreshToken entity = RefreshToken.builder()
                .userId(userId)
                .tokenHash(hash)
                .familyId(familyId)
                .expiresAt(expiresAt)
                .revoked(false)
                .createdAt(now)
                .build();

        refreshTokenRepository.save(entity);
        return rawToken;
    }

    /**
     * Rotates a refresh token. If an already-revoked token is replayed, revokes the entire
     * token family to defend against stolen token replay and forces re-authentication.
     * Note: noRollbackFor ensures family revocation persists even when BusinessException is thrown.
     */
    @Transactional(noRollbackFor = BusinessException.class)
    public RotationResult rotateToken(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new BusinessException("Invalid refresh token");
        }
        String hash = hashToken(rawToken);
        RefreshToken existing = refreshTokenRepository.findByTokenHash(hash)
                .orElseThrow(() -> new BusinessException("Invalid refresh token"));

        if (existing.isRevoked()) {
            // Replay attack detected: revoke the whole token family!
            log.warn("Refresh token reuse detected for userId={} familyId={}. Revoking family.",
                    existing.getUserId(), existing.getFamilyId());
            refreshTokenRepository.revokeAllByFamilyId(existing.getFamilyId());
            throw new BusinessException("Refresh token reuse detected. Session invalidated; please sign in again.");
        }

        Instant now = clock.instant();
        if (!existing.getExpiresAt().isAfter(now)) {
            existing.setRevoked(true);
            refreshTokenRepository.save(existing);
            throw new BusinessException("Refresh token expired. Please sign in again.");
        }

        // Rotate: revoke current token and issue new one in the same family
        existing.setRevoked(true);
        refreshTokenRepository.save(existing);

        String newRawToken = createTokenInFamily(existing.getUserId(), existing.getFamilyId());
        return new RotationResult(existing.getUserId(), newRawToken);
    }

    @Transactional
    public void revokeToken(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return;
        }
        String hash = hashToken(rawToken);
        refreshTokenRepository.findByTokenHash(hash).ifPresent(token -> {
            refreshTokenRepository.revokeAllByFamilyId(token.getFamilyId());
        });
    }

    @Transactional
    public void revokeAllForUser(UUID userId) {
        refreshTokenRepository.revokeAllByUserId(userId);
    }

    @Transactional(readOnly = true)
    public List<com.civic.complaints.dto.auth.UserProfileDtos.UserSessionDto> listActiveSessions(
            UUID userId, String currentRawRefreshToken) {
        UUID currentFamilyId = resolveFamilyId(currentRawRefreshToken).orElse(null);
        List<RefreshToken> active = refreshTokenRepository.findActiveByUserId(userId, clock.instant());
        Map<UUID, RefreshToken> byFamily = new LinkedHashMap<>();
        for (RefreshToken rt : active) {
            byFamily.putIfAbsent(rt.getFamilyId(), rt);
        }
        return byFamily.values().stream()
                .map(rt -> com.civic.complaints.dto.auth.UserProfileDtos.UserSessionDto.builder()
                        .familyId(rt.getFamilyId())
                        .createdAt(rt.getCreatedAt())
                        .expiresAt(rt.getExpiresAt())
                        .current(currentFamilyId != null && currentFamilyId.equals(rt.getFamilyId()))
                        .build())
                .toList();
    }

    @Transactional
    public int revokeOtherSessions(UUID userId, String currentRawRefreshToken) {
        Optional<UUID> currentFamilyId = resolveFamilyId(currentRawRefreshToken);
        if (currentFamilyId.isPresent()) {
            return refreshTokenRepository.revokeOtherFamiliesByUserId(userId, currentFamilyId.get());
        }
        refreshTokenRepository.revokeAllByUserId(userId);
        return 1;
    }

    private Optional<UUID> resolveFamilyId(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return Optional.empty();
        }
        return refreshTokenRepository.findByTokenHash(hashToken(rawToken))
                .map(RefreshToken::getFamilyId);
    }

    public String hashToken(String rawToken) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashBytes = digest.digest(rawToken.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashBytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
