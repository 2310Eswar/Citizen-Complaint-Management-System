package com.civic.complaints.integration;

import com.civic.complaints.dto.auth.*;
import com.civic.complaints.entity.*;
import com.civic.complaints.repository.*;
import com.civic.complaints.security.RateLimitService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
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

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
class Phase3MasterDataIntegrationTest {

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

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private UserRepository userRepository;
    @Autowired private DepartmentRepository departmentRepository;
    @Autowired private WardRepository wardRepository;
    @Autowired private SlaPolicyRepository slaPolicyRepository;
    @Autowired private OfficerRepository officerRepository;
    @Autowired private AdminAuditLogRepository auditLogRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private RateLimitService rateLimitService;

    private String adminToken;
    private String citizenToken;
    private UUID waterDeptId;
    private UUID roadsDeptId;

    @BeforeEach
    void setUp() throws Exception {
        rateLimitService.clearBucketsForTest();
        waterDeptId = UUID.fromString("d1000000-0000-0000-0000-000000000001");
        roadsDeptId = UUID.fromString("d1000000-0000-0000-0000-000000000003");

        adminToken = ensureUserAndLogin("admin@civic.gov", "+919000000001", Role.ADMIN, "DemoPass@2026");
        citizenToken = ensureUserAndLogin("p3.citizen@example.com", "+919700000002", Role.CITIZEN, "Phase3Citizen#2026");
    }

    @Test
    @DisplayName("Departments, Categories, SLA Policies, Optimistic Locking & Deactivation Guards")
    void departmentCategorySlaLifecycleAndGuards() throws Exception {
        // 1. Create Department
        String deptJson = objectMapper.writeValueAsString(Map.of(
                "name", "Parks & Lakes",
                "code", "PRK",
                "contactEmail", "parks@example.com"
        ));
        MvcResult deptCreate = mockMvc.perform(post("/api/admin/departments")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(deptJson))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("PRK"))
                .andExpect(jsonPath("$.version").value(0))
                .andReturn();
        JsonNode createdDept = objectMapper.readTree(deptCreate.getResponse().getContentAsString());
        UUID prkDeptId = UUID.fromString(createdDept.get("id").asText());

        // Case-insensitive duplicate rejected with 409
        mockMvc.perform(post("/api/admin/departments")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", "parks & lakes", "code", "PRK2"))))
                .andExpect(status().isConflict());

        // Create Level 0 and Level 2 officers in Parks dept + Level 2 in Roads dept
        UUID l0Id = createOfficerApi("Parks L0", "parks.l0@example.com", "+919700000010", prkDeptId, createSampleWardIfNeeded(51, "Parks Ward 51", 80.10, 13.01), 0);
        UUID l2ParksId = createOfficerApi("Parks L2", "parks.l2@example.com", "+919700000011", prkDeptId, null, 2);
        UUID l2RoadsId = createOfficerApi("Roads L2", "roads.l2@example.com", "+919700000012", roadsDeptId, null, 2);

        // Assign non-Level-2 head -> 400
        mockMvc.perform(put("/api/admin/departments/" + prkDeptId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "Parks & Lakes",
                                "code", "PRK",
                                "headOfficerId", l0Id,
                                "version", 0
                        ))))
                .andExpect(status().isBadRequest());

        // Assign Level 2 from another dept -> 400
        mockMvc.perform(put("/api/admin/departments/" + prkDeptId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "Parks & Lakes",
                                "code", "PRK",
                                "headOfficerId", l2RoadsId,
                                "version", 0
                        ))))
                .andExpect(status().isBadRequest());

        // Assign valid Level 2 head -> 200 (version increments to 1)
        mockMvc.perform(put("/api/admin/departments/" + prkDeptId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "Parks & Recreation",
                                "code", "PRK",
                                "headOfficerId", l2ParksId,
                                "version", 0
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.headOfficerId").value(l2ParksId.toString()))
                .andExpect(jsonPath("$.version").value(1));

        // Stale version update -> 409 Conflict
        mockMvc.perform(put("/api/admin/departments/" + prkDeptId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "Stale Name",
                                "code", "PRK",
                                "version", 0
                        ))))
                .andExpect(status().isConflict());

        // Department deactivation guard when active officers exist -> 409 with counted message
        mockMvc.perform(post("/api/admin/departments/" + prkDeptId + "/deactivate")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("version", 1))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("2 active officer(s)")));

        // 2. Category CRUD + Auto 4 SLA Policies + Citizen Readable Cache
        MvcResult catCreate = mockMvc.perform(post("/api/admin/categories")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "departmentId", prkDeptId,
                                "name", "Broken Park Bench",
                                "defaultPriority", "LOW"
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID catId = UUID.fromString(objectMapper.readTree(catCreate.getResponse().getContentAsString()).get("id").asText());

        // Verify 4 SLA policies auto-created
        List<SlaPolicy> policies = slaPolicyRepository.findByCategoryIdOrderByPriorityAsc(catId);
        assertEquals(4, policies.size(), "Creating category must auto-create 4 SLA policies");

        // Citizen can read active categories including new one
        mockMvc.perform(get("/api/categories")
                        .header("Authorization", "Bearer " + citizenToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].name", hasItem("Broken Park Bench")));

        // SLA policy validation & update does NOT alter existing complaint SLA deadlines
        SlaPolicy highPolicy = slaPolicyRepository.findByCategoryIdAndPriority(catId, PriorityLevel.HIGH).orElseThrow();
        UUID citizenId = userRepository.findByEmailIgnoreCase("p3.citizen@example.com").orElseThrow().getId();
        UUID sampleComplaintId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO complaints (id, ticket_no, citizen_id, category_id, department_id, priority, status,
                    location, address_text, description, sla_window_seconds, sla_due_at)
                VALUES (?, ?, ?, ?, ?, 'HIGH', 'SUBMITTED',
                    ST_SetSRID(ST_MakePoint(80.12, 13.02), 4326), 'Park Ave', 'Bench issue',
                    86400, TIMESTAMP WITH TIME ZONE '2026-12-01T10:00:00Z')
                """, sampleComplaintId, "CMP-2026-900001", citizenId, catId, prkDeptId);

        // Invalid SLA bounds rejected (resolutionHours=0, escalation > resolution)
        mockMvc.perform(put("/api/admin/sla-policies/" + highPolicy.getId())
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "resolutionHours", 0,
                                "escalationHours", 5,
                                "version", highPolicy.getVersion()
                        ))))
                .andExpect(status().isBadRequest());

        mockMvc.perform(put("/api/admin/sla-policies/" + highPolicy.getId())
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "resolutionHours", 10,
                                "escalationHours", 12,
                                "version", highPolicy.getVersion()
                        ))))
                .andExpect(status().isBadRequest());

        // Valid SLA policy update
        mockMvc.perform(put("/api/admin/sla-policies/" + highPolicy.getId())
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "resolutionHours", 36,
                                "escalationHours", 18,
                                "version", highPolicy.getVersion()
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resolutionHours").value(36));

        // Existing complaint deadline unchanged
        Long existingWindow = jdbcTemplate.queryForObject(
                "SELECT sla_window_seconds FROM complaints WHERE id = ?", Long.class, sampleComplaintId);
        assertEquals(86400L, existingWindow, "SLA policy edits must never modify running complaint deadlines");

        // Category deactivation blocked while open complaint exists -> 409
        mockMvc.perform(post("/api/admin/categories/" + catId + "/deactivate")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("version", 0))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("1 open complaint(s)")));

        // Close complaint -> category deactivation succeeds -> removed from active cache
        jdbcTemplate.update("UPDATE complaints SET status = 'CLOSED' WHERE id = ?", sampleComplaintId);
        mockMvc.perform(post("/api/admin/categories/" + catId + "/deactivate")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("version", 0))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false));

        mockMvc.perform(get("/api/categories")
                        .header("Authorization", "Bearer " + citizenToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].name", not(hasItem("Broken Park Bench"))));

        // Create empty department and deactivate cleanly
        MvcResult emptyDeptRes = mockMvc.perform(post("/api/admin/departments")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", "Temp Empty Dept", "code", "TMP"))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID emptyDeptId = UUID.fromString(objectMapper.readTree(emptyDeptRes.getResponse().getContentAsString()).get("id").asText());
        mockMvc.perform(post("/api/admin/departments/" + emptyDeptId + "/deactivate")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("version", 0))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false));
    }

    @Test
    @DisplayName("Wards: GeoJSON validation, overlap rejection, Ward 99 protection, ST_Covers after edits, and pagination caps")
    void wardSpatialValidationProtectionAndCovers() throws Exception {
        // 1. Ward 99 protection (no edit, no deactivate)
        Ward ward99 = wardRepository.findAll().stream()
                .filter(w -> w.getWardNumber() == 99)
                .findFirst()
                .orElseThrow();

        mockMvc.perform(put("/api/admin/wards/" + ward99.getId())
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "wardNumber", 99,
                                "name", "Hacked",
                                "boundary", multiPoly(80.20, 13.00, 80.21, 13.01),
                                "version", ward99.getVersion()
                        ))))
                .andExpect(status().isConflict());

        mockMvc.perform(post("/api/admin/wards/" + ward99.getId() + "/deactivate")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("version", ward99.getVersion()))))
                .andExpect(status().isConflict());

        // 2. Invalid geometry (self-intersecting bowtie) -> 400
        Map<String, Object> bowtie = Map.of(
                "type", "MultiPolygon",
                "srid", 4326,
                "coordinates", List.of(List.of(List.of(
                        List.of(80.30, 13.20),
                        List.of(80.32, 13.22),
                        List.of(80.32, 13.20),
                        List.of(80.30, 13.22),
                        List.of(80.30, 13.20)
                )))
        );
        mockMvc.perform(post("/api/admin/wards")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("wardNumber", 71, "name", "Bowtie Ward", "boundary", bowtie))))
                .andExpect(status().isBadRequest());

        // Wrong SRID -> 400
        Map<String, Object> wrongSrid = multiPolyWithSrid(80.30, 13.20, 80.31, 13.21, 3857);
        mockMvc.perform(post("/api/admin/wards")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("wardNumber", 72, "name", "Wrong SRID", "boundary", wrongSrid))))
                .andExpect(status().isBadRequest());

        // Oversized polygon (>500 sq km) -> 400
        mockMvc.perform(post("/api/admin/wards")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "wardNumber", 73,
                                "name", "Giant Ward",
                                "boundary", multiPoly(79.50, 12.50, 80.50, 13.50)
                        ))))
                .andExpect(status().isBadRequest());

        // 3. Create valid Ward 74 and verify ST_Covers detection
        MvcResult w74Res = mockMvc.perform(post("/api/admin/wards")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "wardNumber", 74,
                                "name", "Adyar South Test",
                                "boundary", multiPoly(80.24, 13.00, 80.26, 13.02)
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.boundary.type").value("MultiPolygon"))
                .andReturn();
        UUID w74Id = UUID.fromString(objectMapper.readTree(w74Res.getResponse().getContentAsString()).get("id").asText());

        assertEquals("Adyar South Test", wardRepository.findActiveWardByPoint(80.25, 13.01).orElseThrow().getName());
        assertTrue(wardRepository.findActiveWardByPoint(80.27, 13.01).isEmpty());

        // Overlapping another ward returns 409 with conflicting ward name
        mockMvc.perform(post("/api/admin/wards")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "wardNumber", 75,
                                "name", "Overlap Ward",
                                "boundary", multiPoly(80.25, 13.01, 80.27, 13.03)
                        ))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("Adyar South Test")));

        // Edit Ward 74 boundary eastward -> ST_Covers updates immediately
        mockMvc.perform(put("/api/admin/wards/" + w74Id)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "wardNumber", 74,
                                "name", "Adyar Expanded Test",
                                "boundary", multiPoly(80.24, 13.00, 80.28, 13.02),
                                "version", 0
                        ))))
                .andExpect(status().isOk());

        assertEquals("Adyar Expanded Test", wardRepository.findActiveWardByPoint(80.27, 13.01).orElseThrow().getName());

        // Pagination cap test: requesting size=500 is clamped to max 50
        mockMvc.perform(get("/api/admin/wards?size=500")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.size").value(50));
    }

    @Test
    @DisplayName("Officers lifecycle (session revoke, reassignment hook, password reset), sla_time_scale, audit logs & RBAC")
    void officersSystemSettingsAuditAndRbac() throws Exception {
        UUID wardId = createSampleWardIfNeeded(61, "Teynampet Test", 80.21, 13.03);
        UUID officerId = createOfficerApi("Meena Officer", "meena.off@example.com", "+919700000020", waterDeptId, wardId, 0);

        // Officer changes initial password and logs in (gets refresh cookie)
        String tempPass = "TempOfficer#2026";
        AuthResponse initialAuth = loginRaw("meena.off@example.com", tempPass);
        ChangePasswordRequest cp = new ChangePasswordRequest();
        cp.setCurrentPassword(tempPass);
        cp.setNewPassword("MeenaStrong#2026");
        mockMvc.perform(post("/api/auth/change-password")
                        .header("Authorization", "Bearer " + initialAuth.getAccessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(cp)))
                .andExpect(status().isOk());

        MvcResult officerLoginRes = loginResult("meena.off@example.com", "MeenaStrong#2026");
        Cookie officerRefreshCookie = officerLoginRes.getResponse().getCookie("refresh_token");
        String l0Token = objectMapper.readTree(officerLoginRes.getResponse().getContentAsString()).get("accessToken").asText();

        // Filter officers & verify role matrix forbids citizen/officer from admin endpoints
        mockMvc.perform(get("/api/admin/officers?departmentId=" + waterDeptId + "&level=0&search=Meena")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].email").value("meena.off@example.com"));

        // Citizen and Officer receive 403 across all admin write/read endpoints
        mockMvc.perform(post("/api/admin/departments")
                        .header("Authorization", "Bearer " + citizenToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", "Rogue", "code", "RGE"))))
                .andExpect(status().isForbidden());
        mockMvc.perform(put("/api/admin/settings/sla-scale")
                        .header("Authorization", "Bearer " + l0Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("slaTimeScale", 0.5, "version", 0))))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/admin/audit-log")
                        .header("Authorization", "Bearer " + l0Token))
                .andExpect(status().isForbidden());

        // Seed an open complaint assigned to officerId and a CLOSED complaint
        UUID citizenId = userRepository.findByEmailIgnoreCase("p3.citizen@example.com").orElseThrow().getId();
        UUID catId = UUID.fromString("c1000000-0000-0000-0000-000000000001");
        UUID openComplaintId = UUID.randomUUID();
        UUID closedComplaintId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO complaints (id, ticket_no, citizen_id, category_id, department_id, ward_id, assigned_officer_id,
                    priority, status, location, address_text, description, sla_window_seconds, sla_due_at)
                VALUES (?, 'CMP-2026-900011', ?, ?, ?, ?, ?, 'HIGH', 'ASSIGNED',
                    ST_SetSRID(ST_MakePoint(80.22, 13.04), 4326), 'Road 1', 'Pipe leak', 28800, CURRENT_TIMESTAMP + interval '8 hours')
                """, openComplaintId, citizenId, catId, waterDeptId, wardId, officerId);
        jdbcTemplate.update("""
                INSERT INTO complaints (id, ticket_no, citizen_id, category_id, department_id, ward_id, assigned_officer_id,
                    priority, status, location, address_text, description, sla_window_seconds, sla_due_at)
                VALUES (?, 'CMP-2026-900012', ?, ?, ?, ?, ?, 'LOW', 'CLOSED',
                    ST_SetSRID(ST_MakePoint(80.22, 13.04), 4326), 'Road 2', 'Old leak', 28800, CURRENT_TIMESTAMP)
                """, closedComplaintId, citizenId, catId, waterDeptId, wardId, officerId);

        // Deactivate officer -> revokes refresh token AND flags open complaint needs_reassignment=true
        mockMvc.perform(post("/api/admin/officers/" + officerId + "/deactivate")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("version", 0))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false))
                .andExpect(jsonPath("$.version").value(1));

        // Refresh fails after deactivation
        mockMvc.perform(post("/api/auth/refresh")
                        .header("Origin", "http://localhost:5173")
                        .cookie(officerRefreshCookie))
                .andExpect(status().isBadRequest());

        Boolean openFlag = jdbcTemplate.queryForObject("SELECT needs_reassignment FROM complaints WHERE id = ?", Boolean.class, openComplaintId);
        Boolean closedFlag = jdbcTemplate.queryForObject("SELECT needs_reassignment FROM complaints WHERE id = ?", Boolean.class, closedComplaintId);
        assertTrue(Boolean.TRUE.equals(openFlag), "Open complaint must be flagged for reassignment");
        assertFalse(Boolean.TRUE.equals(closedFlag), "Closed complaint must not be flagged for reassignment");

        // Reactivate officer & reset password
        mockMvc.perform(post("/api/admin/officers/" + officerId + "/reactivate")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("version", 1))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.version").value(2));

        String newTempPass = "ResetOfficer#2026";
        mockMvc.perform(post("/api/admin/officers/" + officerId + "/reset-password")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "temporaryPassword", newTempPass,
                                "version", 2
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mustChangePassword").value(true));

        AuthResponse resetLogin = loginRaw("meena.off@example.com", newTempPass);
        assertTrue(resetLogin.getUser().isMustChangePassword());

        // Dynamic sla_time_scale change without restart + public boolean-only check
        mockMvc.perform(get("/api/public/settings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.demoTimingActive").value(false))
                .andExpect(jsonPath("$.slaTimeScale").doesNotExist());

        MvcResult getSetting = mockMvc.perform(get("/api/admin/settings/sla-scale")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn();
        int settingVer = objectMapper.readTree(getSetting.getResponse().getContentAsString()).get("version").asInt();

        mockMvc.perform(put("/api/admin/settings/sla-scale")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("slaTimeScale", 0.016667, "version", settingVer))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.demoTimingActive").value(true));

        mockMvc.perform(get("/api/public/settings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.demoTimingActive").value(true));

        // Verify audit logs contain actions and ZERO passwords
        MvcResult auditRes = mockMvc.perform(get("/api/admin/audit-log?entityType=OFFICER")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isNotEmpty())
                .andReturn();
        String auditJson = auditRes.getResponse().getContentAsString();
        assertFalse(auditJson.contains(newTempPass), "Audit logs must NEVER contain passwords");
        assertFalse(auditJson.contains(tempPass), "Audit logs must NEVER contain temporary passwords");
        assertFalse(auditJson.contains("passwordHash"), "Audit logs must NEVER expose password hashes");
    }

    @Test
    @DisplayName("Single active Department Head constraint, DB users<->officers active trigger, and atomic replace-head")
    void singleActiveDepartmentHead_triggerNoDrift_andAtomicReplaceHead() throws Exception {
        MvcResult deptCreate = mockMvc.perform(post("/api/admin/departments")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "Storm Water Drains",
                                "code", "SWD",
                                "contactEmail", "swd@civic.gov"
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID deptId = UUID.fromString(objectMapper.readTree(deptCreate.getResponse().getContentAsString()).get("id").asText());
        UUID wardId = createSampleWardIfNeeded(52, "SWD Test Ward", 80.12, 13.02);

        UUID head1Id = createOfficerApi("Head One", "swd.head1@example.com", "+919700000101", deptId, null, 2);
        UUID fieldOfficerId = createOfficerApi("Field One", "swd.l0@example.com", "+919700000102", deptId, wardId, 0);

        // Second active Level 2 head via API is rejected (409 Conflict)
        CreateOfficerRequest dupHeadReq = new CreateOfficerRequest();
        dupHeadReq.setFullName("Head Two");
        dupHeadReq.setEmail("swd.head2@example.com");
        dupHeadReq.setMobile("+919700000103");
        dupHeadReq.setTemporaryPassword("TempOfficer#2026");
        dupHeadReq.setDepartmentId(deptId);
        dupHeadReq.setLevel(2);
        dupHeadReq.setDesignation("Duplicate Dept Head");

        mockMvc.perform(post("/api/admin/officers")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(dupHeadReq)))
                .andExpect(status().isConflict());

        // DB trigger enforces zero drift between users.is_active and officers.is_active even on direct SQL writes
        Boolean initialSync = jdbcTemplate.queryForObject(
                "SELECT is_active FROM officers WHERE id = ?", Boolean.class, head1Id);
        assertEquals(Boolean.TRUE, initialSync);

        // Even if direct SQL tries to set officers.is_active = FALSE while users.is_active = TRUE, BEFORE trigger preserves TRUE
        jdbcTemplate.update("UPDATE officers SET is_active = FALSE WHERE id = ?", head1Id);
        Boolean afterDriftedOfficerUpdate = jdbcTemplate.queryForObject(
                "SELECT is_active FROM officers WHERE id = ?", Boolean.class, head1Id);
        assertEquals(Boolean.TRUE, afterDriftedOfficerUpdate, "officers.is_active must mirror users.is_active via trigger");

        // Direct DB insert of a second active L2 officer violates uq_officers_single_active_dept_head
        UUID directUserId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO users (id, full_name, email, mobile, password_hash, role, must_change_password, is_active)
                VALUES (?, 'Direct DB Head', 'direct.l2@example.com', '+919700000104', '$2a$12$1DwyQTQUwF4jpow4S6xpe.epf/MKzocqBX3PWLrPJp0JMy2qSMqsG', 'OFFICER', false, true)
                """, directUserId);
        assertThrows(DataAccessException.class, () -> jdbcTemplate.update("""
                INSERT INTO officers (id, user_id, department_id, ward_id, level, designation, is_active)
                VALUES (?, ?, ?, NULL, 2, 'Direct L2', true)
                """, UUID.randomUUID(), directUserId, deptId));
        jdbcTemplate.update("DELETE FROM users WHERE id = ?", directUserId);

        // Sign in as Head One (change temp password so tokens & refresh cookie can be issued)
        Officer head1 = officerRepository.findById(head1Id).orElseThrow();
        MvcResult tempLoginRes = loginResult("swd.head1@example.com", "TempOfficer#2026");
        String head1TempToken = objectMapper.readTree(tempLoginRes.getResponse().getContentAsString()).get("accessToken").asText();
        mockMvc.perform(post("/api/auth/change-password")
                        .header("Authorization", "Bearer " + head1TempToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "currentPassword", "TempOfficer#2026",
                                "newPassword", "HeadOneNewPass#2026"
                        ))))
                .andExpect(status().isOk());
        MvcResult head1Login = loginResult("swd.head1@example.com", "HeadOneNewPass#2026");
        String head1Access = objectMapper.readTree(head1Login.getResponse().getContentAsString()).get("accessToken").asText();
        Cookie head1RefreshCookie = head1Login.getResponse().getCookie("refresh_token");
        assertNotNull(head1RefreshCookie);

        // Atomically replace department head by promoting & activating Field Officer in same department
        MvcResult replaceRes = mockMvc.perform(post("/api/admin/departments/" + deptId + "/replace-head")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "newHeadOfficerId", fieldOfficerId,
                                "version", 0,
                                "reason", "Scheduled leadership rotation"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.headOfficerId").value(fieldOfficerId.toString()))
                .andExpect(jsonPath("$.version").value(1))
                .andReturn();
        assertNotNull(replaceRes);

        // Old head is deactivated in both users and officers, and all sessions/refresh tokens are revoked
        Officer updatedOldHead = officerRepository.findById(head1Id).orElseThrow();
        assertFalse(updatedOldHead.isActive());
        assertFalse(userRepository.findById(head1.getUser().getId()).orElseThrow().isActive());

        mockMvc.perform(get("/api/users/me")
                        .header("Authorization", "Bearer " + head1Access))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/auth/refresh")
                        .header("Origin", "http://localhost:5173")
                        .cookie(head1RefreshCookie))
                .andExpect(status().isBadRequest());

        // New head is Level 2, active, and ward-cleared
        Officer updatedNewHead = officerRepository.findById(fieldOfficerId).orElseThrow();
        assertEquals(2, updatedNewHead.getLevel());
        assertNull(updatedNewHead.getWardId());
        assertTrue(updatedNewHead.isActive());
        assertTrue(userRepository.findById(updatedNewHead.getUser().getId()).orElseThrow().isActive());

        // Audit log records REPLACE_HEAD
        mockMvc.perform(get("/api/admin/audit-log?entityType=DEPARTMENT&action=REPLACE_HEAD")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[?(@.entityId == '" + deptId + "')]").isNotEmpty());
    }

    private UUID createSampleWardIfNeeded(int wardNum, String name, double lng, double lat) throws Exception {
        for (Ward w : wardRepository.findAll()) {
            if (w.getWardNumber() == wardNum) return w.getId();
        }
        MvcResult res = mockMvc.perform(post("/api/admin/wards")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "wardNumber", wardNum,
                                "name", name,
                                "boundary", multiPoly(lng, lat, lng + 0.02, lat + 0.02)
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    private UUID createOfficerApi(String fullName, String email, String mobile,
                                  UUID deptId, UUID wardId, int level) throws Exception {
        CreateOfficerRequest req = new CreateOfficerRequest();
        req.setFullName(fullName);
        req.setEmail(email);
        req.setMobile(mobile);
        req.setTemporaryPassword("TempOfficer#2026");
        req.setDepartmentId(deptId);
        req.setWardId(wardId);
        req.setLevel(level);
        req.setDesignation("Officer Level " + level);

        MvcResult res = mockMvc.perform(post("/api/admin/officers")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isCreated())
                .andReturn();
        UUID userId = UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
        return officerRepository.findByUserId(userId).orElseThrow().getId();
    }

    private String ensureUserAndLogin(String email, String mobile, Role role, String rawPass) throws Exception {
        if (userRepository.findByEmailIgnoreCase(email).isEmpty()) {
            userRepository.save(User.builder()
                    .fullName(role.name() + " User")
                    .email(email)
                    .mobile(mobile)
                    .passwordHash(passwordEncoder.encode(rawPass))
                    .role(role)
                    .isActive(true)
                    .build());
        }
        return loginRaw(email, rawPass).getAccessToken();
    }

    private AuthResponse loginRaw(String identifier, String password) throws Exception {
        MvcResult res = loginResult(identifier, password);
        return objectMapper.readValue(res.getResponse().getContentAsString(), AuthResponse.class);
    }

    private MvcResult loginResult(String identifier, String password) throws Exception {
        LoginRequest req = new LoginRequest();
        req.setIdentifier(identifier);
        req.setPassword(password);
        return mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isOk())
                .andReturn();
    }

    private Map<String, Object> multiPoly(double minLon, double minLat, double maxLon, double maxLat) {
        return multiPolyWithSrid(minLon, minLat, maxLon, maxLat, 4326);
    }

    private Map<String, Object> multiPolyWithSrid(double minLon, double minLat, double maxLon, double maxLat, int srid) {
        return Map.of(
                "type", "MultiPolygon",
                "srid", srid,
                "coordinates", List.of(List.of(List.of(
                        List.of(minLon, minLat),
                        List.of(maxLon, minLat),
                        List.of(maxLon, maxLat),
                        List.of(minLon, maxLat),
                        List.of(minLon, minLat)
                )))
        );
    }
}
