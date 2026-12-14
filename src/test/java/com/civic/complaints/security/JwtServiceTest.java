package com.civic.complaints.security;

import com.civic.complaints.config.AppSecurityProperties;
import com.civic.complaints.entity.Role;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Date;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class JwtServiceTest {

    private static final String SECRET = "404E635266556A586E3272357538782F413F4428472B4B6250645367566B5970";

    private MutableClock clock;
    private JwtService jwtService;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-11-29T10:00:00Z"));
        AppSecurityProperties props = new AppSecurityProperties(new MockEnvironment());
        props.getJwt().setSecret(SECRET);
        props.getJwt().setExpirationMs(900_000); // 15 minutes
        jwtService = new JwtService(props, clock);
    }

    @Test
    @DisplayName("Generated JWT contains sub, role, officer claims and zero PII")
    void testTokenClaimsAndNoPii() {
        UUID userId = UUID.randomUUID();
        UUID deptId = UUID.randomUUID();
        UUID wardId = UUID.randomUUID();
        UserPrincipal principal = new UserPrincipal(userId, Role.OFFICER, "hash", true, true, false, 1, deptId, wardId);

        String token = jwtService.generateAccessToken(principal);
        Claims claims = jwtService.parseAndValidate(token);

        assertEquals(userId.toString(), claims.getSubject());
        assertEquals("OFFICER", claims.get("role"));
        assertEquals(1, claims.get("level", Integer.class));
        assertEquals(deptId.toString(), claims.get("departmentId"));
        assertEquals(wardId.toString(), claims.get("wardId"));
        assertNull(claims.get("email"));
        assertNull(claims.get("mobile"));
        assertNull(claims.get("fullName"));
    }

    @Test
    @DisplayName("Token expires strictly after 15 minutes")
    void testTokenExpiry() {
        UserPrincipal principal = new UserPrincipal(UUID.randomUUID(), Role.CITIZEN, "hash", true, true, false, null, null, null);
        String token = jwtService.generateAccessToken(principal);

        assertDoesNotThrow(() -> jwtService.parseAndValidate(token));

        // Advance clock by 16 minutes
        clock.advanceSeconds(16 * 60);
        assertThrows(ExpiredJwtException.class, () -> jwtService.parseAndValidate(token));
    }

    @Test
    @DisplayName("Tampered token payload is rejected")
    void testTamperedTokenRejected() {
        UserPrincipal principal = new UserPrincipal(UUID.randomUUID(), Role.CITIZEN, "hash", true, true, false, null, null, null);
        String token = jwtService.generateAccessToken(principal);
        String[] parts = token.split("\\.");
        // Tamper signature character
        String tamperedSig = parts[2].substring(0, parts[2].length() - 2) + "AA";
        String tamperedToken = parts[0] + "." + parts[1] + "." + tamperedSig;

        assertThrows(JwtException.class, () -> jwtService.parseAndValidate(tamperedToken));
    }

    @Test
    @DisplayName("Token signed with a different key is rejected")
    void testWrongKeyRejected() {
        SecretKey wrongKey = Keys.hmacShaKeyFor("AnotherCompletelyDifferentSecretKeyAtLeast32BytesLong!".getBytes(StandardCharsets.UTF_8));
        String foreignToken = Jwts.builder()
                .subject(UUID.randomUUID().toString())
                .claim("role", "ADMIN")
                .issuedAt(Date.from(clock.instant()))
                .expiration(Date.from(clock.instant().plusSeconds(600)))
                .signWith(wrongKey)
                .compact();

        assertThrows(JwtException.class, () -> jwtService.parseAndValidate(foreignToken));
    }

    static class MutableClock extends Clock {
        private Instant current;

        MutableClock(Instant initial) {
            this.current = initial;
        }

        void advanceSeconds(long seconds) {
            this.current = this.current.plusSeconds(seconds);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
