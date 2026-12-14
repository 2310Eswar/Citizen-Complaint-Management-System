package com.civic.complaints.integration;

import com.civic.complaints.dto.auth.*;
import com.civic.complaints.entity.Department;
import com.civic.complaints.entity.Notification;
import com.civic.complaints.entity.NotificationChannelType;
import com.civic.complaints.entity.NotificationStatus;
import com.civic.complaints.entity.OtpPurpose;
import com.civic.complaints.entity.Ward;
import com.civic.complaints.repository.DepartmentRepository;
import com.civic.complaints.repository.NotificationRepository;
import com.civic.complaints.repository.OfficerRepository;
import com.civic.complaints.repository.UserRepository;
import com.civic.complaints.repository.WardRepository;
import com.civic.complaints.security.RateLimitService;
import com.civic.complaints.service.OtpDispatcher;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.MultiPolygon;
import org.locationtech.jts.geom.Polygon;
import org.locationtech.jts.geom.PrecisionModel;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class AuthIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgis = new PostgreSQLContainer<>(
            DockerImageName.parse("postgis/postgis:16-3.4").asCompatibleSubstituteFor("postgres")
    );

    @DynamicPropertySource
    static void configureProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgis::getJdbcUrl);
        registry.add("spring.datasource.username", postgis::getUsername);
        registry.add("spring.datasource.password", postgis::getPassword);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private DepartmentRepository departmentRepository;

    @Autowired
    private WardRepository wardRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private RateLimitService rateLimitService;

    @Autowired
    private NotificationRepository notificationRepository;

    @Autowired
    private OfficerRepository officerRepository;

    @MockitoSpyBean
    private OtpDispatcher otpDispatcher;

    @MockitoSpyBean
    private JavaMailSender javaMailSender;

    private UUID deptWaterId;
    private UUID deptRoadsId;
    private UUID ward1Id;
    private UUID ward2Id;

    @BeforeEach
    void setup() {
        rateLimitService.clearBucketsForTest();
        deptWaterId = UUID.fromString("d1000000-0000-0000-0000-000000000001");
        deptRoadsId = UUID.fromString("d1000000-0000-0000-0000-000000000003");

        var activeWards = wardRepository.findByIsActiveTrueAndIsProtectedFalseOrderByWardNumberAsc();
        if (activeWards.size() < 2) {
            GeometryFactory gf = new GeometryFactory(new PrecisionModel(), 4326);
            Polygon poly1 = gf.createPolygon(new Coordinate[]{
                    new Coordinate(80.25, 13.06), new Coordinate(80.29, 13.06),
                    new Coordinate(80.29, 13.10), new Coordinate(80.25, 13.10),
                    new Coordinate(80.25, 13.06)
            });
            Polygon poly2 = gf.createPolygon(new Coordinate[]{
                    new Coordinate(80.25, 13.10), new Coordinate(80.29, 13.10),
                    new Coordinate(80.29, 13.14), new Coordinate(80.25, 13.14),
                    new Coordinate(80.25, 13.10)
            });
            Ward w1 = wardRepository.save(Ward.builder().wardNumber(101).name("Test Ward 1")
                    .boundary(gf.createMultiPolygon(new Polygon[]{poly1})).build());
            Ward w2 = wardRepository.save(Ward.builder().wardNumber(102).name("Test Ward 2")
                    .boundary(gf.createMultiPolygon(new Polygon[]{poly2})).build());
            ward1Id = w1.getId();
            ward2Id = w2.getId();
        } else {
            ward1Id = activeWards.get(0).getId();
            ward2Id = activeWards.get(1).getId();
        }
    }

    @Test
    @DisplayName("Full E2E Auth Lifecycle + Refresh Reuse Detection + Log Leakage Scan")
    void testFullLifecycleAndLogScan(CapturedOutput output) throws Exception {
        String citizenEmail = "e2e.citizen@example.com";
        String secretPass = "CitizenStrong#2026";

        // 1. Register citizen
        RegisterRequest reg = new RegisterRequest();
        reg.setFullName("E2E Citizen");
        reg.setEmail(citizenEmail);
        reg.setPassword(secretPass);

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(reg)))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.message").exists());

        ArgumentCaptor<String> otpCaptor = ArgumentCaptor.forClass(String.class);
        verify(otpDispatcher, atLeastOnce()).dispatchOtp(eq(citizenEmail), otpCaptor.capture(), eq(OtpPurpose.SIGNUP));
        String otp = otpCaptor.getValue();

        // 2. Verify OTP
        VerifyOtpRequest verifyReq = new VerifyOtpRequest();
        verifyReq.setIdentifier(citizenEmail);
        verifyReq.setOtp(otp);
        verifyReq.setPurpose(OtpPurpose.SIGNUP);

        mockMvc.perform(post("/api/auth/verify-otp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(verifyReq)))
                .andExpect(status().isOk());

        // 3. Login
        LoginRequest loginReq = new LoginRequest();
        loginReq.setIdentifier(citizenEmail);
        loginReq.setPassword(secretPass);

        MvcResult loginResult = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(loginReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.user.role").value("CITIZEN"))
                .andExpect(cookie().exists("refresh_token"))
                .andExpect(cookie().httpOnly("refresh_token", true))
                .andReturn();

        AuthResponse authRes = objectMapper.readValue(loginResult.getResponse().getContentAsString(), AuthResponse.class);
        String accessToken = authRes.getAccessToken();
        Cookie refreshCookie1 = loginResult.getResponse().getCookie("refresh_token");
        assertNotNull(refreshCookie1);

        // 4. Access protected endpoint /api/users/me
        mockMvc.perform(get("/api/users/me")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(citizenEmail));

        // 5. Refresh without Origin/CSRF header fails with 403
        mockMvc.perform(post("/api/auth/refresh")
                        .cookie(refreshCookie1))
                .andExpect(status().isForbidden());

        // 6. Refresh with valid Origin succeeds and rotates cookie
        MvcResult refreshResult = mockMvc.perform(post("/api/auth/refresh")
                        .header("Origin", "http://localhost:5173")
                        .cookie(refreshCookie1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(cookie().exists("refresh_token"))
                .andReturn();

        Cookie refreshCookie2 = refreshResult.getResponse().getCookie("refresh_token");
        assertNotNull(refreshCookie2);
        assertNotEquals(refreshCookie1.getValue(), refreshCookie2.getValue());

        // 7. Replay old revoked cookie1 -> triggers reuse detection & revokes family (cookie2 also invalidated!)
        mockMvc.perform(post("/api/auth/refresh")
                        .header("Origin", "http://localhost:5173")
                        .cookie(refreshCookie1))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/auth/refresh")
                        .header("Origin", "http://localhost:5173")
                        .cookie(refreshCookie2))
                .andExpect(status().isBadRequest());

        // 8. Re-login and logout cleanly
        MvcResult relogin = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(loginReq)))
                .andExpect(status().isOk())
                .andReturn();
        Cookie refreshCookie3 = relogin.getResponse().getCookie("refresh_token");

        mockMvc.perform(post("/api/auth/logout")
                        .header("Origin", "http://localhost:5173")
                        .cookie(refreshCookie3))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/auth/refresh")
                        .header("Origin", "http://localhost:5173")
                        .cookie(refreshCookie3))
                .andExpect(status().isBadRequest());

        // 9. Scan auth logs for secret leakage (password, tokens, non-dev OTP)
        String logs = output.getAll();
        assertFalse(logs.contains(secretPass), "Logs must NEVER contain raw password");
        assertFalse(logs.contains(accessToken), "Logs must NEVER contain JWT access token");
        assertFalse(logs.contains(refreshCookie1.getValue()), "Logs must NEVER contain refresh token");
        assertFalse(logs.contains(otp), "Non-dev logs must NEVER contain OTP");
    }

    @Test
    @DisplayName("Role Matrix, Cross-Department/Ward Scoping, Admin Officer Creation & Forced Password Change")
    void testRoleMatrixAndAdminOfficerCreation() throws Exception {
        // Use single dev-seeded super admin (enforced by partial unique index)
        String adminToken = loginAndGetToken("admin@civic.gov", "DemoPass@2026");

        // Admin creates Officers at Level 0, 1, 2, 3
        String officerPass = "TempOfficer#2026";
        createOfficerViaApi(adminToken, "Officer L0", "l0@civic.gov", "+919100000000", officerPass, deptWaterId, ward1Id, 0);
        createOfficerViaApi(adminToken, "Officer L1", "l1@civic.gov", "+919100000001", officerPass, deptWaterId, ward1Id, 1);
        createOfficerViaApi(adminToken, "Officer L2", "l2@civic.gov", "+919100000002", officerPass, deptWaterId, null, 2);
        createOfficerViaApi(adminToken, "Officer L3", "l3@civic.gov", "+919100000003", officerPass, deptWaterId, null, 3);

        // Register & activate a Citizen
        String citizenToken = registerVerifyAndLogin("matrix.citizen@example.com", "CitizenMatrix#2026");

        // Login L0 and verify mustChangePassword=true, then change password
        AuthResponse l0Auth = loginRaw("l0@civic.gov", officerPass);
        assertTrue(l0Auth.getUser().isMustChangePassword());
        String newL0Pass = "NewOfficerL0#2026";
        ChangePasswordRequest changeReq = new ChangePasswordRequest();
        changeReq.setCurrentPassword(officerPass);
        changeReq.setNewPassword(newL0Pass);

        mockMvc.perform(post("/api/auth/change-password")
                        .header("Authorization", "Bearer " + l0Auth.getAccessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(changeReq)))
                .andExpect(status().isOk());

        AuthResponse l0AuthAfter = loginRaw("l0@civic.gov", newL0Pass);
        assertFalse(l0AuthAfter.getUser().isMustChangePassword());
        String l0Token = l0AuthAfter.getAccessToken();
        String l1Token = loginAndGetToken("l1@civic.gov", officerPass);
        String l2Token = loginAndGetToken("l2@civic.gov", officerPass);
        String l3Token = loginAndGetToken("l3@civic.gov", officerPass);

        // Role Matrix assertions:
        // 1. Unauthenticated -> 401
        mockMvc.perform(get("/api/users/me")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/admin/status")).andExpect(status().isUnauthorized());

        // 2. Citizen cannot access admin or officer endpoints -> 403
        mockMvc.perform(get("/api/admin/status").header("Authorization", "Bearer " + citizenToken)).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/officer/queue-access").header("Authorization", "Bearer " + citizenToken)).andExpect(status().isForbidden());
        CreateOfficerRequest forbiddenOfficer = new CreateOfficerRequest();
        forbiddenOfficer.setFullName("Hack");
        forbiddenOfficer.setEmail("hack@civic.gov");
        forbiddenOfficer.setMobile("+919999999999");
        forbiddenOfficer.setTemporaryPassword("HackPass#2026");
        forbiddenOfficer.setDepartmentId(deptWaterId);
        forbiddenOfficer.setWardId(ward1Id);
        forbiddenOfficer.setLevel(0);
        forbiddenOfficer.setDesignation("Hacker");
        mockMvc.perform(post("/api/admin/officers")
                        .header("Authorization", "Bearer " + citizenToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(forbiddenOfficer)))
                .andExpect(status().isForbidden());

        UUID l0OfficerId = officerRepository.findByUserId(l0AuthAfter.getUser().getId()).orElseThrow().getId();
        UUID l1OfficerId = officerRepository.findByUserId(loginRaw("l1@civic.gov", officerPass).getUser().getId()).orElseThrow().getId();

        // 3. L0 Field Officer: V2 access is strictly assignedOfficerId == me (cross-ward in same dept OK); unassigned 403, other officer 403, supervisor+ 403, admin 403
        mockMvc.perform(get("/api/officer/scope/dept/" + deptWaterId + "/ward/" + ward1Id)
                .header("Authorization", "Bearer " + l0Token)).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/officer/scope/assigned/" + l0OfficerId + "/dept/" + deptWaterId + "/ward/" + ward1Id)
                .header("Authorization", "Bearer " + l0Token)).andExpect(status().isOk());
        mockMvc.perform(get("/api/officer/scope/assigned/" + l0OfficerId + "/dept/" + deptWaterId + "/ward/" + ward2Id)
                .header("Authorization", "Bearer " + l0Token)).andExpect(status().isOk());
        mockMvc.perform(get("/api/officer/scope/assigned/" + l1OfficerId + "/dept/" + deptWaterId + "/ward/" + ward1Id)
                .header("Authorization", "Bearer " + l0Token)).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/officer/scope/dept/" + deptRoadsId + "/ward/" + ward1Id)
                .header("Authorization", "Bearer " + l0Token)).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/officer/supervisor-plus")
                .header("Authorization", "Bearer " + l0Token)).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/admin/status")
                .header("Authorization", "Bearer " + l0Token)).andExpect(status().isForbidden());

        // 4. L1 Supervisor: supervisor+ OK, own dept+ward OK, other ward 403, commissioner 403
        mockMvc.perform(get("/api/officer/supervisor-plus")
                .header("Authorization", "Bearer " + l1Token)).andExpect(status().isOk());
        mockMvc.perform(get("/api/officer/scope/dept/" + deptWaterId + "/ward/" + ward1Id)
                .header("Authorization", "Bearer " + l1Token)).andExpect(status().isOk());
        mockMvc.perform(get("/api/officer/scope/dept/" + deptWaterId + "/ward/" + ward2Id)
                .header("Authorization", "Bearer " + l1Token)).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/officer/commissioner-only")
                .header("Authorization", "Bearer " + l1Token)).andExpect(status().isForbidden());

        // 5. L2 Dept Head: any ward in own dept OK, other dept 403, commissioner 403
        mockMvc.perform(get("/api/officer/scope/dept/" + deptWaterId + "/ward/" + ward1Id)
                .header("Authorization", "Bearer " + l2Token)).andExpect(status().isOk());
        mockMvc.perform(get("/api/officer/scope/dept/" + deptWaterId + "/ward/" + ward2Id)
                .header("Authorization", "Bearer " + l2Token)).andExpect(status().isOk());
        mockMvc.perform(get("/api/officer/scope/dept/" + deptRoadsId + "/ward/" + ward1Id)
                .header("Authorization", "Bearer " + l2Token)).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/officer/commissioner-only")
                .header("Authorization", "Bearer " + l2Token)).andExpect(status().isForbidden());

        // 6. L3 Commissioner: all depts/wards OK, commissioner-only OK, admin status 403
        mockMvc.perform(get("/api/officer/scope/dept/" + deptRoadsId + "/ward/" + ward2Id)
                .header("Authorization", "Bearer " + l3Token)).andExpect(status().isOk());
        mockMvc.perform(get("/api/officer/commissioner-only")
                .header("Authorization", "Bearer " + l3Token)).andExpect(status().isOk());
        mockMvc.perform(get("/api/admin/status")
                .header("Authorization", "Bearer " + l3Token)).andExpect(status().isForbidden());

        // 7. Admin: admin endpoints & commissioner endpoints OK
        mockMvc.perform(get("/api/admin/status")
                .header("Authorization", "Bearer " + adminToken)).andExpect(status().isOk());
        mockMvc.perform(get("/api/officer/commissioner-only")
                .header("Authorization", "Bearer " + adminToken)).andExpect(status().isOk());
    }

    @Test
    @DisplayName("Account Enumeration Prevention and Rate Limiting (429 + Retry-After)")
    void testEnumerationAndRateLimiting() throws Exception {
        String existingEmail = "enum.citizen@example.com";
        registerVerifyAndLogin(existingEmail, "EnumPass#2026");
        rateLimitService.clearBucketsForTest();

        // 1. Register returns identical 202 and message for existing vs non-existing account
        RegisterRequest regKnown = new RegisterRequest();
        regKnown.setFullName("Known");
        regKnown.setEmail(existingEmail);
        regKnown.setPassword("EnumPass#2026");

        RegisterRequest regUnknown = new RegisterRequest();
        regUnknown.setFullName("Unknown");
        regUnknown.setEmail("never.seen@example.com");
        regUnknown.setPassword("EnumPass#2026");

        String res1 = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(regKnown)))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();

        String res2 = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(regUnknown)))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();

        assertEquals(res1, res2, "Register response must be identical to prevent account enumeration");

        // 2. Forgot password returns identical 200 & message for known vs unknown
        ForgotPasswordRequest fpKnown = new ForgotPasswordRequest();
        fpKnown.setIdentifier(existingEmail);
        ForgotPasswordRequest fpUnknown = new ForgotPasswordRequest();
        fpUnknown.setIdentifier("unknown.fp@example.com");

        String fp1 = mockMvc.perform(post("/api/auth/forgot-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(fpKnown)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        String fp2 = mockMvc.perform(post("/api/auth/forgot-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(fpUnknown)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertEquals(fp1, fp2, "Forgot password response must be identical");

        // 3. Login returns identical 401 & message for wrong password vs non-existent user
        LoginRequest badKnown = new LoginRequest();
        badKnown.setIdentifier(existingEmail);
        badKnown.setPassword("WrongPass#9999");

        LoginRequest badUnknown = new LoginRequest();
        badUnknown.setIdentifier("ghost.user@example.com");
        badUnknown.setPassword("WrongPass#9999");

        String l1 = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(badKnown)))
                .andExpect(status().isUnauthorized())
                .andReturn().getResponse().getContentAsString();

        String l2 = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(badUnknown)))
                .andExpect(status().isUnauthorized())
                .andReturn().getResponse().getContentAsString();

        assertEquals(
                objectMapper.readTree(l1).get("message").asText(),
                objectMapper.readTree(l2).get("message").asText(),
                "Login error message must be identical"
        );

        // 4. Rate limit on login triggers 429 with Retry-After after 10 attempts
        for (int i = 0; i < 9; i++) {
            mockMvc.perform(post("/api/auth/login")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(badUnknown)));
        }
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(badUnknown)))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"));
    }

    @Test
    @DisplayName("Profile GET/PATCH, OTP contact-change (generic anti-enum), E.164/lowercase contact dedup, session revoke-others, and per-user /api/notifications")
    void profileUpdate_otpContactChange_normalizedUniqueContacts_sessionRevoke_andNotificationsInbox() throws Exception {
        // 1. E.164 mobile normalization: register with 10-digit Indian mobile -> normalized to +919840011223
        RegisterRequest reg10Digit = new RegisterRequest();
        reg10Digit.setFullName("Ananya Mobile");
        reg10Digit.setMobile("9840011223");
        reg10Digit.setPassword("StrongMobile#2026");

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(reg10Digit)))
                .andExpect(status().isAccepted());

        ArgumentCaptor<String> mobOtpCap = ArgumentCaptor.forClass(String.class);
        verify(otpDispatcher, atLeastOnce()).dispatchOtp(eq("+919840011223"), mobOtpCap.capture(), eq(OtpPurpose.SIGNUP));

        VerifyOtpRequest verifyMob = new VerifyOtpRequest();
        verifyMob.setIdentifier("+919840011223");
        verifyMob.setOtp(mobOtpCap.getValue());
        verifyMob.setPurpose(OtpPurpose.SIGNUP);
        mockMvc.perform(post("/api/auth/verify-otp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(verifyMob)))
                .andExpect(status().isOk());

        // Attempting to register "+919840011223" again gets generic 202 and does not create a duplicate user
        RegisterRequest dupE164 = new RegisterRequest();
        dupE164.setFullName("Dup Mobile");
        dupE164.setMobile("+919840011223");
        dupE164.setPassword("StrongMobile#2026");
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(dupE164)))
                .andExpect(status().isAccepted());
        assertEquals(1, userRepository.findAll().stream()
                .filter(u -> "+919840011223".equals(u.getMobile())).count());

        // 2. Register primary user A + secondary user B; login twice on user A to get two sessions
        String citAEmail = "profile.cit.a@gmail.com";
        String citAPass = "ProfilePass#2026";
        String citAToken1 = registerVerifyAndLogin(citAEmail, citAPass);
        MvcResult login2Res = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"identifier\":\"" + citAEmail + "\",\"password\":\"" + citAPass + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String citAToken2 = objectMapper.readTree(login2Res.getResponse().getContentAsString()).get("accessToken").asText();
        Cookie cookie2 = login2Res.getResponse().getCookie("refresh_token");
        assertNotNull(cookie2);

        String citBToken = registerVerifyAndLogin("profile.cit.b@gmail.com", citAPass);

        // 3. Profile GET/PATCH
        mockMvc.perform(get("/api/users/me/profile")
                        .header("Authorization", "Bearer " + citAToken2))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(citAEmail))
                .andExpect(jsonPath("$.notificationPreferences.emailUpdates").value(true));

        mockMvc.perform(patch("/api/users/me/profile")
                        .header("Authorization", "Bearer " + citAToken2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"Ananya Updated\",\"preferredLanguage\":\"ta\",\"notificationPreferences\":{\"emailUpdates\":false}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value("Ananya Updated"))
                .andExpect(jsonPath("$.preferredLanguage").value("ta"))
                .andExpect(jsonPath("$.notificationPreferences.emailUpdates").value(false))
                .andExpect(jsonPath("$.notificationPreferences.slaAlerts").value(true));

        // 4. OTP-verified contact change: colliding email returns generic 202 (anti-enumeration); fresh email works + normalizes
        mockMvc.perform(post("/api/users/me/contact-change/request")
                        .header("Authorization", "Bearer " + citAToken2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"channel\":\"EMAIL\",\"newContact\":\"PROFILE.CIT.B@GMAIL.COM\"}"))
                .andExpect(status().isAccepted());

        mockMvc.perform(post("/api/users/me/contact-change/request")
                        .header("Authorization", "Bearer " + citAToken2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"channel\":\"EMAIL\",\"newContact\":\"NewEmail.CitA@Gmail.com\"}"))
                .andExpect(status().isAccepted());

        ArgumentCaptor<String> ccOtpCap = ArgumentCaptor.forClass(String.class);
        verify(otpDispatcher, atLeastOnce()).dispatchOtpForUser(
                org.mockito.ArgumentMatchers.any(),
                eq("newemail.cita@gmail.com"),
                ccOtpCap.capture(),
                eq(OtpPurpose.CONTACT_CHANGE_EMAIL));

        mockMvc.perform(post("/api/users/me/contact-change/verify")
                        .header("Authorization", "Bearer " + citAToken2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"channel\":\"EMAIL\",\"newContact\":\"NewEmail.CitA@Gmail.com\",\"otp\":\"" + ccOtpCap.getValue() + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("newemail.cita@gmail.com"));

        // 5. Sessions list & revoke-others keeps cookie2 session alive while revoking session 1
        mockMvc.perform(get("/api/users/me/sessions")
                        .cookie(cookie2)
                        .header("Authorization", "Bearer " + citAToken2))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", org.hamcrest.Matchers.hasSize(2)));

        mockMvc.perform(post("/api/users/me/sessions/revoke-others")
                        .cookie(cookie2)
                        .header("Authorization", "Bearer " + citAToken2))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revokedCount").value(org.hamcrest.Matchers.greaterThanOrEqualTo(1)));

        mockMvc.perform(get("/api/users/me/sessions")
                        .cookie(cookie2)
                        .header("Authorization", "Bearer " + citAToken2))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", org.hamcrest.Matchers.hasSize(1)));

        // 6. Per-user /api/notifications strictly isolated; cross-user /read returns 404
        UUID userAId = userRepository.findByEmailIgnoreCase("newemail.cita@gmail.com").orElseThrow().getId();
        UUID userBId = userRepository.findByEmailIgnoreCase("profile.cit.b@gmail.com").orElseThrow().getId();
        Notification nA = notificationRepository.saveAndFlush(Notification.builder()
                .userId(userAId).title("User A Alert").message("Status updated to IN_PROGRESS.")
                .channel(NotificationChannelType.IN_APP).status(NotificationStatus.PENDING).isRead(false).build());
        Notification nB = notificationRepository.saveAndFlush(Notification.builder()
                .userId(userBId).title("User B Secret Alert").message("Private")
                .channel(NotificationChannelType.IN_APP).status(NotificationStatus.PENDING).isRead(false).build());

        mockMvc.perform(get("/api/notifications")
                        .header("Authorization", "Bearer " + citAToken1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unreadCount").value(1))
                .andExpect(jsonPath("$.content[*].title", org.hamcrest.Matchers.hasItem("User A Alert")))
                .andExpect(jsonPath("$.content[*].title", org.hamcrest.Matchers.not(org.hamcrest.Matchers.hasItem("User B Secret Alert"))));

        mockMvc.perform(post("/api/notifications/" + nB.getId() + "/read")
                        .header("Authorization", "Bearer " + citAToken1))
                .andExpect(status().isNotFound());

        mockMvc.perform(post("/api/notifications/" + nA.getId() + "/read")
                        .header("Authorization", "Bearer " + citAToken1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.read").value(true));

        mockMvc.perform(post("/api/notifications/read-all")
                        .header("Authorization", "Bearer " + citBToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.markedCount").value(1));
    }

    private String registerVerifyAndLogin(String email, String password) throws Exception {
        RegisterRequest reg = new RegisterRequest();
        reg.setFullName("Citizen " + email);
        reg.setEmail(email);
        reg.setPassword(password);

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(reg)))
                .andExpect(status().isAccepted());

        ArgumentCaptor<String> otpCaptor = ArgumentCaptor.forClass(String.class);
        verify(otpDispatcher, atLeastOnce()).dispatchOtp(eq(email), otpCaptor.capture(), eq(OtpPurpose.SIGNUP));

        VerifyOtpRequest verifyReq = new VerifyOtpRequest();
        verifyReq.setIdentifier(email);
        verifyReq.setOtp(otpCaptor.getValue());
        verifyReq.setPurpose(OtpPurpose.SIGNUP);

        mockMvc.perform(post("/api/auth/verify-otp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(verifyReq)))
                .andExpect(status().isOk());

        return loginAndGetToken(email, password);
    }

    private void createOfficerViaApi(String adminToken, String name, String email, String mobile,
                                      String tempPass, UUID deptId, UUID wardId, int level) throws Exception {
        CreateOfficerRequest req = new CreateOfficerRequest();
        req.setFullName(name);
        req.setEmail(email);
        req.setMobile(mobile);
        req.setTemporaryPassword(tempPass);
        req.setDepartmentId(deptId);
        req.setWardId(wardId);
        req.setLevel(level);
        req.setDesignation("Role Level " + level);

        mockMvc.perform(post("/api/admin/officers")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.mustChangePassword").value(true));
    }

    private String loginAndGetToken(String identifier, String password) throws Exception {
        return loginRaw(identifier, password).getAccessToken();
    }

    private AuthResponse loginRaw(String identifier, String password) throws Exception {
        LoginRequest req = new LoginRequest();
        req.setIdentifier(identifier);
        req.setPassword(password);

        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readValue(result.getResponse().getContentAsString(), AuthResponse.class);
    }
}
