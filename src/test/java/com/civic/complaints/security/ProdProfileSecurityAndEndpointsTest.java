package com.civic.complaints.security;

import com.civic.complaints.dto.auth.LoginRequest;
import com.civic.complaints.entity.Role;
import com.civic.complaints.entity.User;
import com.civic.complaints.repository.UserRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("prod")
@Testcontainers
class ProdProfileSecurityAndEndpointsTest {

    @Container
    static PostgreSQLContainer<?> postgis = new PostgreSQLContainer<>(
            DockerImageName.parse("postgis/postgis:16-3.4").asCompatibleSubstituteFor("postgres")
    );

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgis::getJdbcUrl);
        registry.add("spring.datasource.username", postgis::getUsername);
        registry.add("spring.datasource.password", postgis::getPassword);
        registry.add("JWT_SECRET", () -> "404E635266556A586E3272357538782F413F4428472B4B6250645367566B5970");
        registry.add("OTP_HMAC_SECRET", () -> "c2VjdXJlX290cF9obWFjX3NoYTI1Nl9zZWNyZXRfa2V5XzIwMjY=");
        registry.add("DATABASE_PASSWORD", postgis::getPassword);
        registry.add("DATABASE_URL", postgis::getJdbcUrl);
        registry.add("DATABASE_USERNAME", postgis::getUsername);
        registry.add("MAIL_HOST", () -> "localhost");
        registry.add("MAIL_USERNAME", () -> "prod_mailer");
        registry.add("MAIL_PASSWORD", () -> "prod_mail_pass");
        registry.add("FRONTEND_ORIGIN", () -> "https://civic.example.gov");
        registry.add("SUPER_ADMIN_EMAIL", () -> "prod.verify.admin@civic.gov");
        registry.add("SUPER_ADMIN_INITIAL_PASSWORD", () -> "ProdAdminStrong#2026");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping handlerMapping;

    @Test
    @DisplayName("Scaffolding probe endpoints are completely absent in prod profile")
    void scaffoldingEndpointsDoNotExistInProd() throws Exception {
        Set<String> registeredPatterns = handlerMapping.getHandlerMethods().keySet().stream()
                .flatMap(info -> info.getPatternValues().stream())
                .collect(Collectors.toSet());

        List<String> forbiddenScaffoldingPaths = List.of(
                "/api/admin/status",
                "/api/officer/queue-access",
                "/api/officer/supervisor-plus",
                "/api/officer/commissioner-only",
                "/api/officer/scope/dept/{deptId}/ward/{wardId}",
                "/dev/mail-preview",
                "/api/admin/dev/test-email",
                "/api/admin/dev/sla/run-now"
        );

        for (String path : forbiddenScaffoldingPaths) {
            assertFalse(registeredPatterns.contains(path),
                    "Scaffolding path " + path + " must NOT be registered in prod profile");
        }

        // Also confirm an authenticated ADMIN receives 404 (not 200) on /api/admin/status
        String adminEmail = "prod.verify.admin@civic.gov";
        String adminPass = "ProdAdminStrong#2026";
        if (userRepository.findByEmailIgnoreCase(adminEmail).isEmpty()) {
            userRepository.save(User.builder()
                    .fullName("Prod Admin")
                    .email(adminEmail)
                    .mobile("+919222222222")
                    .passwordHash(passwordEncoder.encode(adminPass))
                    .role(Role.ADMIN)
                    .isActive(true)
                    .build());
        }

        LoginRequest loginReq = new LoginRequest();
        loginReq.setIdentifier(adminEmail);
        loginReq.setPassword(adminPass);

        MvcResult loginResult = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(loginReq)))
                .andExpect(status().isOk())
                .andReturn();

        String accessToken = objectMapper.readTree(loginResult.getResponse().getContentAsString())
                .get("accessToken").asText();

        mockMvc.perform(get("/api/admin/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/dev/mail-preview")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isNotFound());

        mockMvc.perform(post("/api/admin/dev/sla/run-now")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isNotFound());

        // Verify sensitive actuator endpoints (/actuator/env, /actuator/configprops) are not exposed
        mockMvc.perform(get("/actuator/env")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/actuator/configprops")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("Refresh cookie sets Secure, HttpOnly, SameSite=Strict, Path=/api/auth in prod profile")
    void refreshCookieIsSecureInProdProfile() throws Exception {
        String email = "prod.cookie.user@civic.gov";
        String pass = "ProdCookieStrong#2026";
        if (userRepository.findByEmailIgnoreCase(email).isEmpty()) {
            userRepository.save(User.builder()
                    .fullName("Prod Cookie User")
                    .email(email)
                    .mobile("+919333333333")
                    .passwordHash(passwordEncoder.encode(pass))
                    .role(Role.CITIZEN)
                    .isActive(true)
                    .build());
        }

        LoginRequest loginReq = new LoginRequest();
        loginReq.setIdentifier(email);
        loginReq.setPassword(pass);

        // 1. Verify Set-Cookie header on /api/auth/login in prod
        MvcResult loginRes = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(loginReq)))
                .andExpect(status().isOk())
                .andReturn();

        String loginSetCookie = loginRes.getResponse().getHeader(HttpHeaders.SET_COOKIE);
        assertNotNull(loginSetCookie, "Set-Cookie header must be present");
        assertTrue(loginSetCookie.contains("HttpOnly"), "Refresh cookie must have HttpOnly: " + loginSetCookie);
        assertTrue(loginSetCookie.contains("Secure"), "Refresh cookie MUST have Secure flag in prod: " + loginSetCookie);
        assertTrue(loginSetCookie.contains("SameSite=Strict"), "Refresh cookie must have SameSite=Strict: " + loginSetCookie);
        assertTrue(loginSetCookie.contains("Path=/api/auth"), "Refresh cookie must be scoped to /api/auth: " + loginSetCookie);

        Cookie refreshCookie = loginRes.getResponse().getCookie("refresh_token");
        assertNotNull(refreshCookie);
        assertTrue(refreshCookie.getSecure());

        // 2. Verify Set-Cookie header on /api/auth/refresh in prod
        MvcResult refreshRes = mockMvc.perform(post("/api/auth/refresh")
                        .header("Origin", "https://civic.example.gov")
                        .cookie(refreshCookie))
                .andExpect(status().isOk())
                .andReturn();

        String rotatedSetCookie = refreshRes.getResponse().getHeader(HttpHeaders.SET_COOKIE);
        assertNotNull(rotatedSetCookie);
        assertTrue(rotatedSetCookie.contains("Secure"), "Rotated refresh cookie MUST have Secure flag in prod: " + rotatedSetCookie);
        assertTrue(rotatedSetCookie.contains("HttpOnly"));
        assertTrue(rotatedSetCookie.contains("SameSite=Strict"));
    }
}
