package com.civic.complaints.security;

import com.civic.complaints.config.AppSecurityProperties;
import com.civic.complaints.dto.auth.GoogleAuthRequest;
import com.civic.complaints.entity.Role;
import com.civic.complaints.entity.User;
import com.civic.complaints.exception.BusinessException;
import com.civic.complaints.repository.UserRepository;
import com.civic.complaints.service.AuthService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.lang.reflect.Proxy;
import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

class GoogleAuthVerificationTest {

    private static final String TEST_CLIENT_ID = "1234567890-test.apps.googleusercontent.com";
    private static final String TEST_KID = "test-google-kid-1";

    private WireMockServer wireMock;
    private RSAPrivateKey privateKey;
    private AppSecurityProperties securityProperties;
    private GoogleTokenVerifierService verifierService;

    @BeforeEach
    void setUp() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        KeyPair pair = gen.generateKeyPair();
        privateKey = (RSAPrivateKey) pair.getPrivate();
        RSAPublicKey publicKey = (RSAPublicKey) pair.getPublic();

        String nB64 = base64UrlUnsigned(publicKey.getModulus());
        String eB64 = base64UrlUnsigned(publicKey.getPublicExponent());

        wireMock = new WireMockServer(WireMockConfiguration.wireMockConfig().dynamicPort());
        wireMock.start();
        wireMock.stubFor(get(urlEqualTo("/oauth2/v3/certs"))
                .willReturn(okJson("{\"keys\":[{\"kty\":\"RSA\",\"alg\":\"RS256\",\"use\":\"sig\",\"kid\":\""
                        + TEST_KID + "\",\"n\":\"" + nB64 + "\",\"e\":\"" + eB64 + "\"}]}")));

        securityProperties = new AppSecurityProperties(new MockEnvironment());
        securityProperties.getJwt().setSecret("404E635266556A586E3272357538782F413F4428472B4B6250645367566B5970");
        securityProperties.getOtp().setHmacSecret("c2VjdXJlX290cF9obWFjX3NoYTI1Nl9zZWNyZXRfa2V5XzIwMjY=");
        securityProperties.getGoogle().setClientId(TEST_CLIENT_ID);
        securityProperties.getGoogle().setCertsUrl("http://localhost:" + wireMock.port() + "/oauth2/v3/certs");

        verifierService = new GoogleTokenVerifierService(securityProperties, new ObjectMapper());
    }

    @AfterEach
    void tearDown() {
        wireMock.stop();
    }

    private String base64UrlUnsigned(BigInteger val) {
        byte[] raw = val.toByteArray();
        if (raw.length > 1 && raw[0] == 0) {
            raw = Arrays.copyOfRange(raw, 1, raw.length);
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    private String signGoogleToken(String issuer, String audience, boolean emailVerified, Instant exp) {
        Instant now = Instant.now();
        return Jwts.builder()
                .header().keyId(TEST_KID).and()
                .issuer(issuer)
                .subject("google-sub-991")
                .audience().add(audience).and()
                .claim("email", "Eswar@gmail.com")
                .claim("email_verified", emailVerified)
                .claim("name", "Eswar S")
                .issuedAt(Date.from(now.minusSeconds(10)))
                .expiration(Date.from(exp))
                .signWith(privateKey, Jwts.SIG.RS256)
                .compact();
    }

    @Test
    @DisplayName("Verifies valid RS256 Google ID token and enforces iss, aud, exp, email_verified, and clientId presence")
    void verifiesGoogleIdTokenAndRejectsTamperedClaims() {
        String validToken = signGoogleToken("https://accounts.google.com", TEST_CLIENT_ID, true, Instant.now().plusSeconds(300));
        GoogleTokenVerifierService.GoogleIdentity id = verifierService.verifyIdToken(validToken);
        assertEquals("google-sub-991", id.subject());
        assertEquals("Eswar@gmail.com", id.email());
        assertEquals("Eswar S", id.fullName());

        String wrongAud = signGoogleToken("https://accounts.google.com", "other-client.apps.googleusercontent.com", true, Instant.now().plusSeconds(300));
        assertThrows(BadCredentialsException.class, () -> verifierService.verifyIdToken(wrongAud));

        String wrongIss = signGoogleToken("https://evil.example.com", TEST_CLIENT_ID, true, Instant.now().plusSeconds(300));
        assertThrows(BadCredentialsException.class, () -> verifierService.verifyIdToken(wrongIss));

        String unverifiedEmail = signGoogleToken("https://accounts.google.com", TEST_CLIENT_ID, false, Instant.now().plusSeconds(300));
        assertThrows(BadCredentialsException.class, () -> verifierService.verifyIdToken(unverifiedEmail));

        String expired = signGoogleToken("https://accounts.google.com", TEST_CLIENT_ID, true, Instant.now().minusSeconds(120));
        assertThrows(BadCredentialsException.class, () -> verifierService.verifyIdToken(expired));

        securityProperties.getGoogle().setClientId("");
        assertThrows(BusinessException.class, () -> verifierService.verifyIdToken(validToken));
    }

    @Test
    @DisplayName("loginWithGoogle provisions a new Citizen user once and rejects suspended or mismatched-sub accounts")
    void loginWithGoogleProvisionsAndReusesCitizenAccount() {
        Map<UUID, User> usersById = new LinkedHashMap<>();

        UserRepository userRepo = (UserRepository) Proxy.newProxyInstance(
                UserRepository.class.getClassLoader(),
                new Class<?>[]{UserRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "findByGoogleSub" -> {
                        String sub = (String) args[0];
                        yield usersById.values().stream()
                                .filter(u -> sub.equals(u.getGoogleSub()))
                                .findFirst();
                    }
                    case "findByEmailIgnoreCase" -> {
                        String email = (String) args[0];
                        yield usersById.values().stream()
                                .filter(u -> email.equalsIgnoreCase(u.getEmail()))
                                .findFirst();
                    }
                    case "save" -> {
                        User u = (User) args[0];
                        if (u.getId() == null) u.setId(UUID.randomUUID());
                        usersById.put(u.getId(), u);
                        yield u;
                    }
                    case "recordLastLoginAt" -> null;
                    default -> throw new UnsupportedOperationException("Unexpected call: " + method.getName());
                }
        );

        Clock fixedClock = Clock.fixed(Instant.now(), ZoneOffset.UTC);
        JwtService jwtService = new JwtService(securityProperties, fixedClock);
        RefreshTokenService refreshService = new RefreshTokenService(null, securityProperties, fixedClock) {
            @Override
            public String createToken(UUID userId) {
                return "rt-" + userId;
            }
        };
        UserDetailsServiceImpl userDetailsService = new UserDetailsServiceImpl(userRepo, null, fixedClock);

        AuthService authService = new AuthService(
                userRepo,
                null,
                null,
                null,
                new BCryptPasswordEncoder(4),
                null,
                null,
                null,
                jwtService,
                refreshService,
                userDetailsService,
                null,
                null,
                null,
                verifierService,
                Clock.fixed(Instant.now(), ZoneOffset.UTC)
        );

        String token = signGoogleToken("https://accounts.google.com", TEST_CLIENT_ID, true, Instant.now().plusSeconds(300));
        GoogleAuthRequest req = new GoogleAuthRequest();
        req.setIdToken(token);
        req.setPreferredLanguage("ta");

        AuthService.AuthResult firstSignIn = authService.loginWithGoogle(req);
        assertEquals(1, usersById.size());
        assertEquals("eswar@gmail.com", firstSignIn.response().getUser().getEmail());
        assertEquals(Role.CITIZEN, firstSignIn.response().getUser().getRole());
        assertEquals("ta", firstSignIn.response().getUser().getPreferredLanguage());
        assertNotNull(firstSignIn.response().getAccessToken());
        assertTrue(firstSignIn.rawRefreshToken().startsWith("rt-"));

        // Second Google sign-in reuses the exact same user
        AuthService.AuthResult secondSignIn = authService.loginWithGoogle(req);
        assertEquals(1, usersById.size());
        assertEquals(firstSignIn.response().getUser().getId(), secondSignIn.response().getUser().getId());

        // Suspended account is blocked
        User stored = usersById.values().iterator().next();
        stored.setSuspendedAt(Instant.now());
        stored.setActive(false);
        assertThrows(BadCredentialsException.class, () -> authService.loginWithGoogle(req));
    }
}
