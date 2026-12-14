
package com.civic.complaints.security;

import com.civic.complaints.config.AppSecurityProperties;
import com.civic.complaints.entity.RefreshToken;
import com.civic.complaints.exception.BusinessException;
import com.civic.complaints.repository.RefreshTokenRepository;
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
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RefreshTokenServiceTest {

    @Mock
    private RefreshTokenRepository refreshTokenRepository;

    private JwtServiceTest.MutableClock clock;
    private RefreshTokenService refreshTokenService;

    @BeforeEach
    void setUp() {
        clock = new JwtServiceTest.MutableClock(Instant.parse("2026-11-29T10:00:00Z"));
        AppSecurityProperties props = new AppSecurityProperties(new MockEnvironment());
        props.getJwt().setRefreshExpirationMs(604_800_000L);
        refreshTokenService = new RefreshTokenService(refreshTokenRepository, props, clock);
    }

    @Test
    @DisplayName("Token stored as SHA-256 hash and rotates within same family")
    void testCreateAndRotateToken() {
        UUID userId = UUID.randomUUID();
        when(refreshTokenRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        String raw1 = refreshTokenService.createToken(userId);
        ArgumentCaptor<RefreshToken> captor = ArgumentCaptor.forClass(RefreshToken.class);
        verify(refreshTokenRepository).save(captor.capture());
        RefreshToken token1 = captor.getValue();

        assertNotEquals(raw1, token1.getTokenHash());
        assertEquals(64, token1.getTokenHash().length()); // SHA-256 hex length
        assertFalse(token1.isRevoked());

        when(refreshTokenRepository.findByTokenHash(token1.getTokenHash())).thenReturn(Optional.of(token1));

        RefreshTokenService.RotationResult rotation = refreshTokenService.rotateToken(raw1);
        assertEquals(userId, rotation.userId());
        assertNotEquals(raw1, rotation.newRawToken());
        assertTrue(token1.isRevoked());

        // Verify newly saved token shares the same familyId
        ArgumentCaptor<RefreshToken> secondCaptor = ArgumentCaptor.forClass(RefreshToken.class);
        verify(refreshTokenRepository, times(3)).save(secondCaptor.capture());
        RefreshToken token2 = secondCaptor.getAllValues().get(2);
        assertEquals(token1.getFamilyId(), token2.getFamilyId());
        assertFalse(token2.isRevoked());
    }

    @Test
    @DisplayName("Replaying a revoked refresh token revokes the entire token family")
    void testReuseDetectionRevokesFamily() {
        UUID userId = UUID.randomUUID();
        UUID familyId = UUID.randomUUID();
        String rawOld = "old_raw_token";
        String hashOld = refreshTokenService.hashToken(rawOld);

        RefreshToken revokedOldToken = RefreshToken.builder()
                .id(UUID.randomUUID())
                .userId(userId)
                .tokenHash(hashOld)
                .familyId(familyId)
                .expiresAt(clock.instant().plusSeconds(3600))
                .revoked(true)
                .createdAt(clock.instant())
                .build();

        when(refreshTokenRepository.findByTokenHash(hashOld)).thenReturn(Optional.of(revokedOldToken));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> refreshTokenService.rotateToken(rawOld));
        assertTrue(ex.getMessage().contains("reuse detected"));

        verify(refreshTokenRepository).revokeAllByFamilyId(familyId);
    }
}
