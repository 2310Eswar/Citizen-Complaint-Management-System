package com.civic.complaints.security;

import com.civic.complaints.config.AppSecurityProperties;
import com.civic.complaints.entity.Role;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Service
public class JwtService {

    private final SecretKey signingKey;
    private final long expirationMs;
    private final Clock clock;

    public JwtService(AppSecurityProperties properties, Clock clock) {
        this.signingKey = Keys.hmacShaKeyFor(properties.getJwt().getSecret().getBytes(StandardCharsets.UTF_8));
        this.expirationMs = properties.getJwt().getExpirationMs();
        this.clock = clock;
    }

    public String generateAccessToken(UserPrincipal principal) {
        Instant now = clock.instant();
        Instant expiry = now.plusMillis(expirationMs);

        Map<String, Object> claims = new HashMap<>();
        claims.put("role", principal.getRole().name());
        claims.put("tv", principal.getTokenVersion());
        if (principal.getRole() == Role.OFFICER) {
            claims.put("level", principal.getOfficerLevel());
            if (principal.getDepartmentId() != null) {
                claims.put("departmentId", principal.getDepartmentId().toString());
            }
            if (principal.getWardId() != null) {
                claims.put("wardId", principal.getWardId().toString());
            }
        }
        // Never include PII (name, email, mobile) in JWT claims

        return Jwts.builder()
                .claims(claims)
                .subject(principal.getId().toString())
                .issuedAt(Date.from(now))
                .expiration(Date.from(expiry))
                .signWith(signingKey)
                .compact();
    }

    public Claims parseAndValidate(String token) throws JwtException {
        return Jwts.parser()
                .verifyWith(signingKey)
                .clock(() -> Date.from(clock.instant()))
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    public UserPrincipal extractPrincipal(Claims claims) {
        UUID userId = UUID.fromString(claims.getSubject());
        Role role = Role.valueOf(claims.get("role", String.class));
        Integer level = claims.get("level", Integer.class);
        String deptStr = claims.get("departmentId", String.class);
        String wardStr = claims.get("wardId", String.class);
        UUID deptId = deptStr != null ? UUID.fromString(deptStr) : null;
        UUID wardId = wardStr != null ? UUID.fromString(wardStr) : null;
        Number tvNum = claims.get("tv", Number.class);
        long tokenVersion = tvNum != null ? tvNum.longValue() : 0L;

        return new UserPrincipal(userId, role, "", true, true, false, level, deptId, wardId, tokenVersion);
    }

    public long getExpirationSeconds() {
        return expirationMs / 1000L;
    }
}
