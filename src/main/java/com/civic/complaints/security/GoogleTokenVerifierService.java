package com.civic.complaints.security;

import com.civic.complaints.config.AppSecurityProperties;
import com.civic.complaints.exception.BusinessException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;

import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.Key;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Service
@RequiredArgsConstructor
@Slf4j
public class GoogleTokenVerifierService {

    private static final Set<String> ALLOWED_ISSUERS = Set.of(
            "https://accounts.google.com",
            "accounts.google.com"
    );
    private static final Duration JWKS_TTL = Duration.ofMinutes(15);
    private static final Duration MIN_REFRESH_GAP = Duration.ofSeconds(30);

    private final AppSecurityProperties securityProperties;
    private final ObjectMapper objectMapper;

    private final Map<String, PublicKey> cachedKeys = new ConcurrentHashMap<>();
    private volatile Instant cacheLoadedAt = Instant.EPOCH;
    private volatile Instant lastRefreshAttempt = Instant.EPOCH;
    private final Object refreshLock = new Object();

    public record GoogleIdentity(String subject, String email, String fullName) {}

    /**
     * Cryptographically verify a Google Identity Services ID token (RS256 against Google JWKS)
     * and enforce issuer, audience, expiry, and email_verified=true.
     */
    public GoogleIdentity verifyIdToken(String idToken) {
        String configuredClientId = securityProperties.getGoogle().getClientId();
        if (configuredClientId == null || configuredClientId.isBlank() || configuredClientId.contains("${")) {
            throw new BusinessException("Google Sign-In is not configured on the server");
        }
        if (idToken == null || idToken.isBlank()) {
            throw new BadCredentialsException("Google ID token is required");
        }

        Claims claims;
        try {
            claims = Jwts.parser()
                    .keyLocator(this::locateSigningKey)
                    .clockSkewSeconds(60)
                    .build()
                    .parseSignedClaims(idToken.trim())
                    .getPayload();
        } catch (JwtException | IllegalArgumentException ex) {
            log.debug("Rejected Google ID token during verification: {}", ex.getMessage());
            throw new BadCredentialsException("Invalid or expired Google credential");
        }

        String issuer = claims.getIssuer();
        if (issuer == null || !ALLOWED_ISSUERS.contains(issuer)) {
            throw new BadCredentialsException("Invalid Google token issuer");
        }

        Set<String> audiences = claims.getAudience();
        if (audiences == null || !audiences.contains(configuredClientId.trim())) {
            throw new BadCredentialsException("Google token audience mismatch");
        }

        Object emailVerified = claims.get("email_verified");
        boolean verified = Boolean.TRUE.equals(emailVerified)
                || "true".equalsIgnoreCase(String.valueOf(emailVerified));
        if (!verified) {
            throw new BadCredentialsException("Google account email must be verified");
        }

        String subject = claims.getSubject();
        String email = claims.get("email", String.class);
        if (subject == null || subject.isBlank() || email == null || email.isBlank()) {
            throw new BadCredentialsException("Google token missing required identity claims");
        }

        String name = claims.get("name", String.class);
        if (name == null || name.isBlank()) {
            int atIdx = email.indexOf('@');
            name = atIdx > 0 ? email.substring(0, atIdx) : email;
        }
        return new GoogleIdentity(subject.trim(), email.trim(), name.trim());
    }

    private Key locateSigningKey(Header header) {
        String kid = (header instanceof JwsHeader jwsHeader) ? jwsHeader.getKeyId() : null;
        if (kid == null || kid.isBlank()) {
            throw new JwtException("Google ID token missing key id (kid)");
        }
        PublicKey key = resolveKey(kid);
        if (key == null) {
            throw new JwtException("Unknown Google signing key id: " + kid);
        }
        return key;
    }

    private PublicKey resolveKey(String kid) {
        Instant now = Instant.now();
        PublicKey existing = cachedKeys.get(kid);
        if (existing != null && Duration.between(cacheLoadedAt, now).compareTo(JWKS_TTL) < 0) {
            return existing;
        }

        synchronized (refreshLock) {
            now = Instant.now();
            existing = cachedKeys.get(kid);
            boolean expired = Duration.between(cacheLoadedAt, now).compareTo(JWKS_TTL) >= 0;
            boolean canRefresh = Duration.between(lastRefreshAttempt, now).compareTo(MIN_REFRESH_GAP) >= 0;
            if ((existing == null || expired) && canRefresh) {
                refreshJwks(now);
            }
            return cachedKeys.get(kid);
        }
    }

    private void refreshJwks(Instant now) {
        lastRefreshAttempt = now;
        String certsUrl = securityProperties.getGoogle().getCertsUrl();
        try {
            int connectMs = Math.max(1000, securityProperties.getGoogle().getConnectTimeoutMs());
            int readMs = Math.max(1000, securityProperties.getGoogle().getReadTimeoutMs());
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofMillis(connectMs))
                    .build();
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(certsUrl))
                    .timeout(Duration.ofMillis(readMs))
                    .GET()
                    .build();
            HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                log.warn("Failed to fetch Google JWKS from {}: HTTP {}", certsUrl, resp.statusCode());
                return;
            }
            JsonNode root = objectMapper.readTree(resp.body());
            JsonNode keysNode = root.path("keys");
            if (!keysNode.isArray()) {
                return;
            }
            Map<String, PublicKey> parsed = new HashMap<>();
            KeyFactory rsaFactory = KeyFactory.getInstance("RSA");
            Base64.Decoder urlDecoder = Base64.getUrlDecoder();

            for (JsonNode jwk : keysNode) {
                if (!"RSA".equals(jwk.path("kty").asText())) continue;
                String kid = jwk.path("kid").asText("");
                String nB64 = jwk.path("n").asText("");
                String eB64 = jwk.path("e").asText("");
                if (kid.isBlank() || nB64.isBlank() || eB64.isBlank()) continue;
                BigInteger modulus = new BigInteger(1, urlDecoder.decode(nB64));
                BigInteger exponent = new BigInteger(1, urlDecoder.decode(eB64));
                PublicKey pub = rsaFactory.generatePublic(new RSAPublicKeySpec(modulus, exponent));
                parsed.put(kid, pub);
            }
            if (!parsed.isEmpty()) {
                cachedKeys.clear();
                cachedKeys.putAll(parsed);
                cacheLoadedAt = now;
            }
        } catch (Exception ex) {
            log.warn("Error refreshing Google JWKS keys from {}: {}", certsUrl, ex.getMessage());
        }
    }
}
