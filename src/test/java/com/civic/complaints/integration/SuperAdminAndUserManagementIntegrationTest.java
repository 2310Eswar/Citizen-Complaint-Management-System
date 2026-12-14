package com.civic.complaints.integration;

import com.civic.complaints.dto.admin.AdminUserDtos.*;
import com.civic.complaints.dto.auth.CreateOfficerRequest;
import com.civic.complaints.dto.auth.LoginRequest;
import com.civic.complaints.dto.complaint.ComplaintSubmissionResponse;
import com.civic.complaints.dto.complaint.CreateComplaintRequest;
import com.civic.complaints.entity.*;
import com.civic.complaints.repository.*;
import com.civic.complaints.security.RateLimitService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icegreen.greenmail.configuration.GreenMailConfiguration;
import com.icegreen.greenmail.junit5.GreenMailExtension;
import com.icegreen.greenmail.util.ServerSetupTest;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.MultiPolygon;
import org.locationtech.jts.geom.PrecisionModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
class SuperAdminAndUserManagementIntegrationTest {

    private static final GeometryFactory GF = new GeometryFactory(new PrecisionModel(), 4326);

    @Container
    static PostgreSQLContainer<?> postgis = new PostgreSQLContainer<>(
            DockerImageName.parse("postgis/postgis:16-3.4").asCompatibleSubstituteFor("postgres")
    );

    @RegisterExtension
    static GreenMailExtension greenMail = new GreenMailExtension(ServerSetupTest.SMTP.dynamicPort())
            .withConfiguration(GreenMailConfiguration.aConfig().withDisabledAuthentication())
            .withPerMethodLifecycle(false);

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgis::getJdbcUrl);
        registry.add("spring.datasource.username", postgis::getUsername);
        registry.add("spring.datasource.password", postgis::getPassword);
        registry.add("spring.mail.host", () -> "localhost");
        registry.add("spring.mail.port", () -> greenMail.getSmtp().getPort());
        registry.add("app.mail.console-otp-logging", () -> "false");
        registry.add("app.admin.reveal-contact-rate-limit-per-min", () -> "3");
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private OfficerRepository officerRepository;
    @Autowired private WardRepository wardRepository;
    @Autowired private DepartmentRepository departmentRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private ComplaintRepository complaintRepository;
    @Autowired private AdminAuditLogRepository auditLogRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private RateLimitService rateLimitService;
    @Autowired private JdbcTemplate jdbcTemplate;

    private UUID waterDeptId;
    private UUID wardId;
    private UUID waterCatId;

    private String superAdminToken;
    private UUID superAdminId;
    private String commissionerToken;
    private String l2Token;
    private String l1Token;
    private String l0Token;
    private String citizenToken;
    private User citizenUser;
    private Officer officerL0;

    @BeforeEach
    void setUp() throws Exception {
        rateLimitService.clearBucketsForTest();

        waterDeptId = departmentRepository.findAll().stream()
                .filter(d -> "WTR".equalsIgnoreCase(d.getCode()))
                .findFirst().orElseThrow().getId();
        waterCatId = categoryRepository.findAll().stream()
                .filter(c -> c.getDepartmentId().equals(waterDeptId))
                .findFirst().orElseThrow().getId();
        wardId = ensureWard(55, "UserMgmt Test Ward", 80.2400, 13.0500, 80.2800, 13.0900).getId();

        superAdminId = userRepository.findFirstByRole(Role.ADMIN).orElseThrow().getId();
        superAdminToken = login("admin@civic.gov", "DemoPass@2026");

        officerL0 = ensureOfficer("um.l0@civic.gov", "+919811100001", waterDeptId, wardId, 0);
        ensureOfficer("um.l1@civic.gov", "+919811100002", waterDeptId, wardId, 1);
        ensureOfficer("um.l2@civic.gov", "+919811100003", waterDeptId, null, 2);
        ensureOfficer("um.l3@civic.gov", "+919811100004", waterDeptId, null, 3);

        l0Token = login("um.l0@civic.gov", "UserMgmtPass#2026");
        l1Token = login("um.l1@civic.gov", "UserMgmtPass#2026");
        l2Token = login("um.l2@civic.gov", "UserMgmtPass#2026");
        commissionerToken = login("um.l3@civic.gov", "UserMgmtPass#2026");

        citizenUser = ensureUser("Kaveri Sundaram", "kaveri.real@gmail.com", "+917812345690", Role.CITIZEN);
        citizenToken = login("kaveri.real@gmail.com", "UserMgmtPass#2026");
    }

    @Test
    @DisplayName("Database partial unique index rejects a second ADMIN row and API paths forbid creating/promoting an ADMIN")
    void singleSuperAdminEnforcedInDbAndAllApiPaths() throws Exception {
        // 1. Direct DB attempt to insert a second ADMIN row must fail with DataIntegrityViolationException
        assertThrows(DataIntegrityViolationException.class, () ->
                userRepository.saveAndFlush(User.builder()
                        .fullName("Rogue Second Admin")
                        .email("rogue.admin@civic.gov")
                        .mobile("+919999998888")
                        .passwordHash(passwordEncoder.encode("RogueAdmin#2026"))
                        .role(Role.ADMIN)
                        .isActive(true)
                        .build())
        );

        // 2. Officer creation rejects attempted role=ADMIN
        String createPayload = objectMapper.writeValueAsString(Map.of(
                "fullName", "Attempted Admin",
                "email", "attempted.admin@civic.gov",
                "mobile", "+919988776655",
                "temporaryPassword", "TempStrongPass#2026",
                "departmentId", waterDeptId.toString(),
                "wardId", wardId.toString(),
                "level", 0,
                "designation", "Officer",
                "role", "ADMIN"
        ));
        mockMvc.perform(post("/api/admin/officers")
                        .header("Authorization", "Bearer " + superAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createPayload))
                .andExpect(status().isBadRequest());
        assertEquals(1L, userRepository.countByRole(Role.ADMIN));

        // 3. Officer update rejects role field and keeps OFFICER role intact
        Officer freshOff = officerRepository.findById(officerL0.getId()).orElseThrow();
        String updatePayload = objectMapper.writeValueAsString(Map.of(
                "departmentId", waterDeptId.toString(),
                "wardId", wardId.toString(),
                "level", 0,
                "designation", "Updated Field Eng",
                "version", freshOff.getVersion(),
                "role", "ADMIN"
        ));
        mockMvc.perform(put("/api/admin/officers/" + freshOff.getId())
                        .header("Authorization", "Bearer " + superAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(updatePayload))
                .andExpect(status().isBadRequest());
        assertEquals(Role.OFFICER, userRepository.findById(freshOff.getUser().getId()).orElseThrow().getRole());

        // 4. User action endpoints reject role field tampering
        User freshCit = userRepository.findById(citizenUser.getId()).orElseThrow();
        mockMvc.perform(post("/api/admin/users/" + freshCit.getId() + "/restrict-posting")
                        .header("Authorization", "Bearer " + superAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "reason", "Attempted role change",
                                "version", freshCit.getVersion(),
                                "role", "ADMIN"
                        ))))
                .andExpect(status().isBadRequest());
        assertEquals(Role.CITIZEN, userRepository.findById(freshCit.getId()).orElseThrow().getRole());
    }

    @Test
    @DisplayName("Role matrix returns 401 unauthenticated and 403 for citizen, L0, L1, L2, and Commissioner L3 across user & admin endpoints")
    void roleMatrixForbidsEveryoneExceptSuperAdmin() throws Exception {
        UUID targetId = citizenUser.getId();
        String reasonedBody = objectMapper.writeValueAsString(Map.of("reason", "Valid administrative reason", "version", 0));
        String versionedBody = objectMapper.writeValueAsString(Map.of("version", 0));
        String anonBody = objectMapper.writeValueAsString(Map.of("confirmationPhrase", "ANONYMIZE", "version", 0));

        List<org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder> requests = List.of(
                get("/api/admin/users"),
                get("/api/admin/users/" + targetId),
                post("/api/admin/users/" + targetId + "/reveal-contact").contentType(MediaType.APPLICATION_JSON).content(reasonedBody),
                post("/api/admin/users/" + targetId + "/suspend").contentType(MediaType.APPLICATION_JSON).content(reasonedBody),
                post("/api/admin/users/" + targetId + "/reactivate").contentType(MediaType.APPLICATION_JSON).content(versionedBody),
                post("/api/admin/users/" + targetId + "/restrict-posting").contentType(MediaType.APPLICATION_JSON).content(reasonedBody),
                post("/api/admin/users/" + targetId + "/allow-posting").contentType(MediaType.APPLICATION_JSON).content(versionedBody),
                post("/api/admin/users/" + targetId + "/send-password-reset").contentType(MediaType.APPLICATION_JSON).content(versionedBody),
                post("/api/admin/users/" + targetId + "/anonymize").contentType(MediaType.APPLICATION_JSON).content(anonBody),
                get("/api/admin/departments"),
                get("/api/admin/officers"),
                get("/api/admin/wards"),
                get("/api/admin/categories"),
                get("/api/admin/sla-policies"),
                get("/api/admin/audit-log")
        );

        for (var reqBuilder : requests) {
            // Unauthenticated -> 401
            mockMvc.perform(reqBuilder).andExpect(status().isUnauthorized());
        }

        for (String nonAdminToken : List.of(citizenToken, l0Token, l1Token, l2Token, commissionerToken)) {
            for (var reqBuilder : List.of(
                    get("/api/admin/users"),
                    get("/api/admin/users/" + targetId),
                    post("/api/admin/users/" + targetId + "/reveal-contact").contentType(MediaType.APPLICATION_JSON).content(reasonedBody),
                    post("/api/admin/users/" + targetId + "/suspend").contentType(MediaType.APPLICATION_JSON).content(reasonedBody),
                    post("/api/admin/users/" + targetId + "/reactivate").contentType(MediaType.APPLICATION_JSON).content(versionedBody),
                    post("/api/admin/users/" + targetId + "/restrict-posting").contentType(MediaType.APPLICATION_JSON).content(reasonedBody),
                    post("/api/admin/users/" + targetId + "/allow-posting").contentType(MediaType.APPLICATION_JSON).content(versionedBody),
                    post("/api/admin/users/" + targetId + "/send-password-reset").contentType(MediaType.APPLICATION_JSON).content(versionedBody),
                    post("/api/admin/users/" + targetId + "/anonymize").contentType(MediaType.APPLICATION_JSON).content(anonBody),
                    get("/api/admin/departments"),
                    get("/api/admin/officers")
            )) {
                mockMvc.perform(reqBuilder.header("Authorization", "Bearer " + nonAdminToken))
                        .andExpect(status().isForbidden());
            }
        }
    }

    @Test
    @DisplayName("Self-protection prevents suspending, restricting, or anonymizing super admin")
    void superAdminSelfProtection() throws Exception {
        User admin = userRepository.findById(superAdminId).orElseThrow();
        mockMvc.perform(post("/api/admin/users/" + superAdminId + "/suspend")
                        .header("Authorization", "Bearer " + superAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "reason", "Self suspend attempt",
                                "version", admin.getVersion()
                        ))))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/admin/users/" + superAdminId + "/restrict-posting")
                        .header("Authorization", "Bearer " + superAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "reason", "Self restrict attempt",
                                "version", admin.getVersion()
                        ))))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/admin/users/" + superAdminId + "/anonymize")
                        .header("Authorization", "Bearer " + superAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "confirmationPhrase", "ANONYMIZE",
                                "version", admin.getVersion()
                        ))))
                .andExpect(status().isBadRequest());

        assertTrue(userRepository.findById(superAdminId).orElseThrow().isActive());
    }

    @Test
    @DisplayName("Pagination, masking, search by masked contact, reveal-contact rate limit & audit, and anonymous privacy")
    void maskingPaginationRevealAndAnonymousComplaintPrivacy() throws Exception {
        // Submit an anonymous complaint by citizenUser
        ComplaintSubmissionResponse anonComplaint = submitComplaint(
                citizenToken, waterCatId, 13.0650, 80.2550, "Secret anonymous water leak report", true);

        // List users filtering by masked email search -> returns masked contacts only, never raw email/mobile
        MvcResult listRes = mockMvc.perform(get("/api/admin/users")
                        .header("Authorization", "Bearer " + superAdminToken)
                        .param("role", "CITIZEN")
                        .param("search", "k***@gmail.com")
                        .param("page", "0")
                        .param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].maskedEmail").value("k***@gmail.com"))
                .andExpect(jsonPath("$.content[0].maskedMobile").value("+91*****90"))
                .andReturn();

        String listJson = listRes.getResponse().getContentAsString();
        assertFalse(listJson.contains("kaveri.real@gmail.com"), "List endpoint must mask raw email");
        assertFalse(listJson.contains("+917812345690"), "List endpoint must mask raw mobile");

        // Search by masked mobile pattern "78*****90"
        mockMvc.perform(get("/api/admin/users")
                        .header("Authorization", "Bearer " + superAdminToken)
                        .param("role", "CITIZEN")
                        .param("search", "78*****90"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(citizenUser.getId().toString()));

        // User detail shows counts only; NEVER links to or exposes anonymous complaint ID, ticketNo, or address
        MvcResult detailRes = mockMvc.perform(get("/api/admin/users/" + citizenUser.getId())
                        .header("Authorization", "Bearer " + superAdminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.maskedEmail").value("k***@gmail.com"))
                .andExpect(jsonPath("$.lastLoginAt").isNotEmpty())
                .andExpect(jsonPath("$.totalComplaints").value(1))
                .andReturn();

        String detailJson = detailRes.getResponse().getContentAsString();
        assertFalse(detailJson.contains("kaveri.real@gmail.com"), "User detail must mask raw email");
        assertFalse(detailJson.contains(anonComplaint.getTicketNo()), "User detail must NEVER expose anonymous ticketNo");
        assertFalse(detailJson.contains(anonComplaint.getId().toString()), "User detail must NEVER expose anonymous complaint UUID");

        // Reveal contact without reason -> 400
        User freshCit = userRepository.findById(citizenUser.getId()).orElseThrow();
        mockMvc.perform(post("/api/admin/users/" + citizenUser.getId() + "/reveal-contact")
                        .header("Authorization", "Bearer " + superAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "", "version", freshCit.getVersion()))))
                .andExpect(status().isBadRequest());

        // Reveal contact with reason -> returns full email & mobile and records audit log
        mockMvc.perform(post("/api/admin/users/" + citizenUser.getId() + "/reveal-contact")
                        .header("Authorization", "Bearer " + superAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "reason", "Escalation phone follow-up",
                                "version", freshCit.getVersion()
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("kaveri.real@gmail.com"))
                .andExpect(jsonPath("$.mobile").value("+917812345690"));

        mockMvc.perform(get("/api/admin/audit-log")
                        .header("Authorization", "Bearer " + superAdminToken)
                        .param("entityId", citizenUser.getId().toString())
                        .param("action", "REVEAL_CONTACT"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].reason").value("Escalation phone follow-up"));

        // Rate limit check (test limit set to 3/min): 2nd & 3rd succeed, 4th -> 429 with Retry-After
        for (int i = 0; i < 2; i++) {
            mockMvc.perform(post("/api/admin/users/" + citizenUser.getId() + "/reveal-contact")
                            .header("Authorization", "Bearer " + superAdminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "reason", "Verification call " + i,
                                    "version", freshCit.getVersion()
                            ))))
                    .andExpect(status().isOk());
        }
        mockMvc.perform(post("/api/admin/users/" + citizenUser.getId() + "/reveal-contact")
                        .header("Authorization", "Bearer " + superAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "reason", "Excess call",
                                "version", freshCit.getVersion()
                        ))))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"));
    }

    @Test
    @DisplayName("Full lifecycle: suspend revokes active JWT & refresh tokens immediately, reactivate, restrict posting (403), password reset OTP, anonymize")
    void suspendRestrictResetAndAnonymizeLifecycle() throws Exception {
        // Fresh citizen session (access token + refresh cookie)
        MvcResult loginRes = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "identifier", "kaveri.real@gmail.com",
                                "password", "UserMgmtPass#2026"
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        String activeAccessToken = objectMapper.readTree(loginRes.getResponse().getContentAsString()).get("accessToken").asText();
        Cookie refreshCookie = loginRes.getResponse().getCookie("refresh_token");
        assertNotNull(refreshCookie);

        ComplaintSubmissionResponse existingComplaint = submitComplaint(
                activeAccessToken, waterCatId, 13.0660, 80.2560, "Existing complaint before suspension", false);

        User cit = userRepository.findById(citizenUser.getId()).orElseThrow();
        int initialVersion = cit.getVersion();

        // 1. Stale optimistic lock version -> 409 Conflict
        mockMvc.perform(post("/api/admin/users/" + cit.getId() + "/suspend")
                        .header("Authorization", "Bearer " + superAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "reason", "Abuse investigation",
                                "version", initialVersion + 99
                        ))))
                .andExpect(status().isConflict());

        // 2. Suspend user -> active access token stops working IMMEDIATELY, refresh fails, login fails
        MvcResult suspendRes = mockMvc.perform(post("/api/admin/users/" + cit.getId() + "/suspend")
                        .header("Authorization", "Bearer " + superAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "reason", "Repeated spam reports",
                                "version", initialVersion
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUSPENDED"))
                .andReturn();
        int suspendedVersion = objectMapper.readTree(suspendRes.getResponse().getContentAsString()).get("version").asInt();

        mockMvc.perform(get("/api/users/me").header("Authorization", "Bearer " + activeAccessToken))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/auth/refresh")
                        .header("Origin", "http://localhost:5173")
                        .cookie(refreshCookie))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "identifier", "kaveri.real@gmail.com",
                                "password", "UserMgmtPass#2026"
                        ))))
                .andExpect(status().isUnauthorized());

        // Existing complaint remains untouched in DB
        assertTrue(complaintRepository.findById(existingComplaint.getId()).isPresent());

        // 3. Reactivate user -> login works again
        MvcResult reactivateRes = mockMvc.perform(post("/api/admin/users/" + cit.getId() + "/reactivate")
                        .header("Authorization", "Bearer " + superAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "reason", "Appeal reviewed",
                                "version", suspendedVersion
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andReturn();
        int activeVersion = objectMapper.readTree(reactivateRes.getResponse().getContentAsString()).get("version").asInt();

        String newToken = login("kaveri.real@gmail.com", "UserMgmtPass#2026");

        // 4. Restrict posting -> citizen can log in & track own complaint (200), but POST /api/complaints returns 403 with clear message
        MvcResult restrictRes = mockMvc.perform(post("/api/admin/users/" + cit.getId() + "/restrict-posting")
                        .header("Authorization", "Bearer " + superAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "reason", "Duplicate spam flooding",
                                "version", activeVersion
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RESTRICTED"))
                .andReturn();
        int restrictedVersion = objectMapper.readTree(restrictRes.getResponse().getContentAsString()).get("version").asInt();

        mockMvc.perform(get("/api/complaints/" + existingComplaint.getId())
                        .header("Authorization", "Bearer " + newToken))
                .andExpect(status().isOk());

        mockMvc.perform(buildComplaintRequest(waterCatId, 13.0670, 80.2570, "Blocked post test", false)
                        .header("Authorization", "Bearer " + newToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message", containsString("Duplicate spam flooding")));

        // 5. Allow posting + send password reset OTP
        MvcResult allowRes = mockMvc.perform(post("/api/admin/users/" + cit.getId() + "/allow-posting")
                        .header("Authorization", "Bearer " + superAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "reason", "Restriction lifted",
                                "version", restrictedVersion
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andReturn();
        int allowedVersion = objectMapper.readTree(allowRes.getResponse().getContentAsString()).get("version").asInt();

        int beforeMails = greenMail.getReceivedMessages().length;
        MvcResult resetRes = mockMvc.perform(post("/api/admin/users/" + cit.getId() + "/send-password-reset")
                        .header("Authorization", "Bearer " + superAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "reason", "Citizen requested help",
                                "version", allowedVersion
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        int resetVersion = objectMapper.readTree(resetRes.getResponse().getContentAsString()).get("version").asInt();

        // Wait briefly for async @EventListener email dispatch
        for (int i = 0; i < 30 && greenMail.getReceivedMessages().length == beforeMails; i++) {
            Thread.sleep(100);
        }
        assertTrue(greenMail.getReceivedMessages().length > beforeMails, "Password reset OTP email must be dispatched");

        // 6. Anonymize requires exact confirmation phrase; is irreversible; keeps complaints as public records
        mockMvc.perform(post("/api/admin/users/" + cit.getId() + "/anonymize")
                        .header("Authorization", "Bearer " + superAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "confirmationPhrase", "WRONG",
                                "version", resetVersion
                        ))))
                .andExpect(status().isBadRequest());

        MvcResult anonRes = mockMvc.perform(post("/api/admin/users/" + cit.getId() + "/anonymize")
                        .header("Authorization", "Bearer " + superAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "confirmationPhrase", "ANONYMIZE",
                                "reason", "User erasure request",
                                "version", resetVersion
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value("Anonymized User"))
                .andExpect(jsonPath("$.status").value("ANONYMIZED"))
                .andReturn();
        int anonVersion = objectMapper.readTree(anonRes.getResponse().getContentAsString()).get("version").asInt();

        // Active token immediately stops working
        mockMvc.perform(get("/api/users/me").header("Authorization", "Bearer " + newToken))
                .andExpect(status().isUnauthorized());

        // Complaints preserved
        assertTrue(complaintRepository.findById(existingComplaint.getId()).isPresent());

        // Irreversible: cannot reactivate or anonymize twice
        mockMvc.perform(post("/api/admin/users/" + cit.getId() + "/reactivate")
                        .header("Authorization", "Bearer " + superAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("version", anonVersion))))
                .andExpect(status().isConflict());

        // Audit logs recorded cleanly with zero secrets
        List<AdminAuditLog> userLogs = auditLogRepository.findAll().stream()
                .filter(l -> "USER".equals(l.getEntityType()) && cit.getId().equals(l.getEntityId()))
                .toList();
        assertTrue(userLogs.size() >= 6);
        String serializedLogs = objectMapper.writeValueAsString(userLogs);
        assertFalse(serializedLogs.contains("UserMgmtPass#2026"));
        assertFalse(serializedLogs.contains("kaveri.real@gmail.com"));
    }

    private Ward ensureWard(int number, String name, double minX, double minY, double maxX, double maxY) {
        return wardRepository.findByWardNumber(number).orElseGet(() -> {
            org.locationtech.jts.geom.Polygon poly = GF.createPolygon(new Coordinate[]{
                    new Coordinate(minX, minY), new Coordinate(maxX, minY),
                    new Coordinate(maxX, maxY), new Coordinate(minX, maxY), new Coordinate(minX, minY)
            });
            MultiPolygon mp = GF.createMultiPolygon(new org.locationtech.jts.geom.Polygon[]{poly});
            mp.setSRID(4326);
            return wardRepository.saveAndFlush(Ward.builder()
                    .wardNumber(number).name(name).boundary(mp).isActive(true).isProtected(false).build());
        });
    }

    private User ensureUser(String fullName, String email, String mobile, Role role) {
        return userRepository.findByEmailIgnoreCase(email).orElseGet(() ->
                userRepository.saveAndFlush(User.builder()
                        .fullName(fullName)
                        .email(email)
                        .mobile(mobile)
                        .passwordHash(passwordEncoder.encode("UserMgmtPass#2026"))
                        .role(role)
                        .preferredLanguage("en")
                        .isActive(true)
                        .build()));
    }

    private Officer ensureOfficer(String email, String mobile, UUID deptId, UUID wardId, int level) {
        User u = ensureUser("Officer " + email, email, mobile, Role.OFFICER);
        return officerRepository.findByUserId(u.getId()).orElseGet(() ->
                officerRepository.saveAndFlush(Officer.builder()
                        .user(u).departmentId(deptId).wardId(wardId).level(level).designation("Officer L" + level).build()));
    }

    private String login(String email, String pass) throws Exception {
        LoginRequest req = new LoginRequest();
        req.setIdentifier(email);
        req.setPassword(pass);
        MvcResult res = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode node = objectMapper.readTree(res.getResponse().getContentAsString());
        return node.get("accessToken").asText();
    }

    private org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder buildComplaintRequest(
            UUID categoryId, double lat, double lng, String desc, boolean anon) throws Exception {
        CreateComplaintRequest req = CreateComplaintRequest.builder()
                .categoryId(categoryId)
                .description(desc)
                .latitude(lat)
                .longitude(lng)
                .accuracyMeters(12.0)
                .address("Ward 55 Test Street")
                .addressSource(AddressSource.MANUAL)
                .isAnonymous(anon)
                .build();
        MockMultipartFile payload = new MockMultipartFile("payload", "payload.json",
                MediaType.APPLICATION_JSON_VALUE, objectMapper.writeValueAsBytes(req));
        MockMultipartFile image = new MockMultipartFile("files", "before.png",
                MediaType.IMAGE_PNG_VALUE, tinyPngBytes());
        return multipart("/api/complaints").file(payload).file(image);
    }

    private ComplaintSubmissionResponse submitComplaint(
            String token, UUID categoryId, double lat, double lng, String desc, boolean anon) throws Exception {
        MvcResult res = mockMvc.perform(buildComplaintRequest(categoryId, lat, lng, desc, anon)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readValue(res.getResponse().getContentAsString(), ComplaintSubmissionResponse.class);
    }

    private byte[] tinyPngBytes() throws Exception {
        BufferedImage img = new BufferedImage(120, 120, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.BLUE);
        g.fillRect(0, 0, 120, 120);
        g.dispose();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(img, "png", baos);
        return baos.toByteArray();
    }
}
