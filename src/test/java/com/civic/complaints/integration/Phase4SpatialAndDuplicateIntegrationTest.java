package com.civic.complaints.integration;

import com.civic.complaints.dto.complaint.ComplaintDetailDto;
import com.civic.complaints.dto.complaint.ComplaintSubmissionResponse;
import com.civic.complaints.dto.complaint.CreateComplaintRequest;
import com.civic.complaints.entity.*;
import com.civic.complaints.repository.*;
import com.civic.complaints.security.RateLimitService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.locationtech.jts.geom.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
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

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
class Phase4SpatialAndDuplicateIntegrationTest {

    private static final GeometryFactory GF = new GeometryFactory(new PrecisionModel(), 4326);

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
    @Autowired private WardRepository wardRepository;
    @Autowired private ComplaintRepository complaintRepository;
    @Autowired private AdminAuditLogRepository auditLogRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private RateLimitService rateLimitService;

    private final UUID waterCategoryId = UUID.fromString("c1000000-0000-0000-0000-000000000001");
    private final UUID potholeCategoryId = UUID.fromString("c1000000-0000-0000-0000-000000000004");

    private String citizen1Token;
    private String citizen2Token;
    private String citizen3Token;

    @BeforeEach
    void setUp() throws Exception {
        rateLimitService.clearBucketsForTest();
        seedBaseWards();
        citizen1Token = ensureCitizenAndLogin("p4.c1@demo.com", "+919800000001", "Phase4Cit1#2026");
        citizen2Token = ensureCitizenAndLogin("p4.c2@demo.com", "+919800000002", "Phase4Cit2#2026");
        citizen3Token = ensureCitizenAndLogin("p4.c3@demo.com", "+919800000003", "Phase4Cit3#2026");
    }

    @Test
    @DisplayName("Duplicates: 49m merges, 51m does not, diff category/closed parent ignored, no double count, parent status mirrored")
    void duplicateDetectionRulesAndParentStatusMirroring() throws Exception {
        double baseLat = 13.080000;
        double baseLng = 80.270000;

        // 1. Citizen 1 submits root complaint
        ComplaintSubmissionResponse root = submitJson(citizen1Token, potholeCategoryId,
                "Deep pothole near bus bay causing accidents.", baseLat, baseLng, false, null);
        assertFalse(root.isMerged());
        assertEquals(1, root.getAffectedCount());

        // 2. Same citizen reporting again ~20m away is NOT double-counted
        double lat20m = baseLat + 0.00018; // ~20 m north
        ComplaintSubmissionResponse sameCitRepeat = submitJson(citizen1Token, potholeCategoryId,
                "Reporting same pothole again 20m away.", lat20m, baseLng, false, null);
        assertTrue(sameCitRepeat.isMerged());
        assertEquals(root.getTicketNo(), sameCitRepeat.getParentTicketNo());
        assertEquals(1, sameCitRepeat.getAffectedCount());

        // 3. Citizen 2 reporting ~49m away (~0.000441 deg lat = ~49.0m) MERGES
        double lat49m = baseLat + 0.000440;
        // Verify nearby returns rounded distance without description or exact coordinates
        mockMvc.perform(get("/api/complaints/nearby")
                        .header("Authorization", "Bearer " + citizen2Token)
                        .param("lat", String.valueOf(lat49m))
                        .param("lon", String.valueOf(baseLng))
                        .param("categoryId", potholeCategoryId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].ticketNo", is(root.getTicketNo())))
                .andExpect(jsonPath("$[0].distanceMeters", is(50)))
                .andExpect(jsonPath("$[0].description").doesNotExist())
                .andExpect(jsonPath("$[0].latitude").doesNotExist());

        ComplaintSubmissionResponse merged49 = submitJson(citizen2Token, potholeCategoryId,
                "Same pothole spotted 49m away by neighbor.", lat49m, baseLng, false, null);
        assertTrue(merged49.isMerged());
        assertEquals(root.getTicketNo(), merged49.getParentTicketNo());
        assertNotEquals(root.getTicketNo(), merged49.getTicketNo());
        assertEquals(2, merged49.getAffectedCount());

        // 4. Citizen 2 reporting again near the same parent does NOT increment affectedCount again
        ComplaintSubmissionResponse c2Again = submitJson(citizen2Token, potholeCategoryId,
                "Citizen 2 clicking report again on same issue.", lat49m, baseLng, false, null);
        assertTrue(c2Again.isMerged());
        assertEquals(merged49.getId(), c2Again.getId());
        assertEquals(2, c2Again.getAffectedCount());

        // 5. Citizen 3 at ~51.5m (~0.000464 deg lat) does NOT merge
        double lat51m = baseLat + 0.000464;
        ComplaintSubmissionResponse separate51 = submitJson(citizen3Token, potholeCategoryId,
                "Distinct road crater 51m further up the street.", lat51m, baseLng, false, null);
        assertFalse(separate51.isMerged());
        assertNull(separate51.getParentTicketNo());

        // 6. Different category at 5m away does NOT merge
        ComplaintSubmissionResponse diffCategory = submitJson(citizen3Token, waterCategoryId,
                "Water main burst right beside the pothole.", baseLat + 0.00004, baseLng, false, null);
        assertFalse(diffCategory.isMerged());

        // 7. Parent status change is mirrored dynamically when child is read (never copied to child row)
        jdbcTemplate.update("UPDATE complaints SET status = 'IN_PROGRESS', escalation_level = 1 WHERE id = ?", root.getId());
        MvcResult childDetailRes = mockMvc.perform(get("/api/complaints/" + merged49.getId())
                        .header("Authorization", "Bearer " + citizen2Token))
                .andExpect(status().isOk())
                .andReturn();
        ComplaintDetailDto childDetail = objectMapper.readValue(
                childDetailRes.getResponse().getContentAsString(), ComplaintDetailDto.class);
        assertEquals(ComplaintStatus.IN_PROGRESS, childDetail.getStatus());
        assertEquals(1, childDetail.getEscalationLevel());

        // 8. Resolved/Closed/Rejected parent does NOT attract new merges (also resolve separate51 so nothing else is within 50m)
        jdbcTemplate.update("UPDATE complaints SET status = 'RESOLVED' WHERE id IN (?, ?)", root.getId(), separate51.getId());
        ComplaintSubmissionResponse afterResolved = submitJson(citizen3Token, potholeCategoryId,
                "New pothole appeared after previous one resolved.", baseLat + 0.00005, baseLng, false, null);
        assertFalse(afterResolved.isMerged());
    }

    @Test
    @DisplayName("Concurrent duplicate submissions create exactly one root parent with accurate affected_count")
    void concurrentDuplicatesCreateSingleParentWithExactCount() throws Exception {
        double lat = 13.091000;
        double lng = 80.261000;

        int racers = 6;
        List<String> tokens = new ArrayList<>();
        for (int i = 0; i < racers; i++) {
            tokens.add(ensureCitizenAndLogin("p4.racer" + i + "@demo.com", "+91981110000" + i, "RacerPass#2026"));
        }

        ExecutorService pool = Executors.newFixedThreadPool(racers);
        CountDownLatch ready = new CountDownLatch(racers);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<ComplaintSubmissionResponse>> futures = new ArrayList<>();

        for (int i = 0; i < racers; i++) {
            final int idx = i;
            futures.add(pool.submit(() -> {
                ready.countDown();
                go.await();
                return submitJson(tokens.get(idx), potholeCategoryId,
                        "Concurrent report #" + idx + " on same manhole collapse.", lat + idx * 0.00001, lng, false, null);
            }));
        }

        assertTrue(ready.await(15, TimeUnit.SECONDS));
        go.countDown();

        List<ComplaintSubmissionResponse> responses = new ArrayList<>();
        for (Future<ComplaintSubmissionResponse> f : futures) {
            responses.add(f.get(20, TimeUnit.SECONDS));
        }
        pool.shutdown();

        long rootCount = responses.stream().filter(r -> !r.isMerged()).count();
        long childCount = responses.stream().filter(ComplaintSubmissionResponse::isMerged).count();
        assertEquals(1, rootCount, "Concurrent submissions must produce exactly ONE parent");
        assertEquals(racers - 1, childCount, "All other concurrent submissions must merge into that parent");

        UUID rootId = responses.stream().filter(r -> !r.isMerged()).findFirst().orElseThrow().getId();
        Integer finalAffected = jdbcTemplate.queryForObject(
                "SELECT affected_count FROM complaints WHERE id = ?", Integer.class, rootId);
        assertEquals(racers, finalAffected);
    }

    @Test
    @DisplayName("Ward detection: inside, edge (ST_Covers), overlap tie-break, Ward 99 fallback + audit, and outside service area 422")
    void wardDetectionEdgeOverlapTieBreakAndFallback() throws Exception {
        // Inside Ward 1
        ComplaintSubmissionResponse inW1 = submitJson(citizen1Token, potholeCategoryId,
                "Street cave-in strictly inside Ward 1 polygon.", 13.075, 80.270, false, null);
        assertEquals("Central Business Ward (Test)", inW1.getWardName());

        // Exactly on northern border between Ward 1 (lat<=13.10) and Ward 2 (lat>=13.10) -> ST_Covers matches both, lowest wardNumber (1) wins
        ComplaintSubmissionResponse onEdge = submitJson(citizen1Token, potholeCategoryId,
                "Broken slab right on dividing road boundary 13.10.", 13.100000, 80.270000, false, null);
        assertEquals("Central Business Ward (Test)", onEdge.getWardName());

        // Deliberate tolerated overlap zone between Ward 10 and Ward 11 -> lowest ward_number (10) wins deterministically
        ensureOverlapWards();
        ComplaintSubmissionResponse overlap = submitJson(citizen2Token, potholeCategoryId,
                "Issue in overlapping boundary area between Ward 10 and 11.", 13.155, 80.225, false, null);
        assertEquals("Overlap Ward Ten", overlap.getWardName());

        // Inside Chennai bounding box [12.80..13.30, 79.95..80.38] but uncovered by any active ward -> Ward 99 fallback + audit
        long beforeAuditCount = auditLogRepository.count();
        ComplaintSubmissionResponse fallback = submitJson(citizen3Token, potholeCategoryId,
                "Uncovered suburban lane still inside bounding box.", 12.850, 80.050, false, null);
        assertEquals("Unassigned", fallback.getWardName());
        assertTrue(auditLogRepository.count() > beforeAuditCount);
        Integer auditCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM admin_audit_logs WHERE action = 'UNASSIGNED_WARD_FALLBACK' AND entity_id = ?",
                Integer.class, fallback.getId());
        assertEquals(1, auditCount);

        // Outside configured service-area bounding box -> 422 Unprocessable Entity
        CreateComplaintRequest outsideReq = CreateComplaintRequest.builder()
                .categoryId(potholeCategoryId)
                .description("Out of bounds coordinates in another city.")
                .latitude(28.6139)
                .longitude(77.2090)
                .addressSource(AddressSource.MANUAL)
                .build();
        MockMultipartFile payload = new MockMultipartFile("payload", "payload.json",
                MediaType.APPLICATION_JSON_VALUE, objectMapper.writeValueAsBytes(outsideReq));
        mockMvc.perform(multipart("/api/complaints")
                        .file(payload)
                        .header("Authorization", "Bearer " + citizen3Token))
                .andExpect(status().isUnprocessableEntity());
    }

    @Test
    @DisplayName("EXPLAIN ANALYZE proves GiST index scan on 100,000 complaints for ST_DWithin and GiST index scan for Ward ST_Covers")
    void explainAnalyzeProvesIndexScanOn100kComplaintsAndWards() {
        // Seed 100,000 complaints rapidly inside PostgreSQL
        UUID rootCitizenId = userRepository.findByEmailIgnoreCase("p4.c1@demo.com").orElseThrow().getId();
        UUID deptId = UUID.fromString("d1000000-0000-0000-0000-000000000003");
        UUID wardId = wardRepository.findByWardNumber(1).orElseThrow().getId();

        jdbcTemplate.execute("""
                INSERT INTO complaints (
                    id, ticket_no, citizen_id, category_id, department_id, ward_id,
                    priority, status, location, address_text, description,
                    sla_window_seconds, sla_due_at, created_at, updated_at
                )
                SELECT
                    uuid_generate_v4(),
                    'CMP-2025-' || LPAD(gs::text, 6, '0'),
                    '%s'::uuid,
                    '%s'::uuid,
                    '%s'::uuid,
                    '%s'::uuid,
                    'HIGH',
                    'SUBMITTED',
                    ST_SetSRID(ST_MakePoint(79.95 + (gs %% 430) * 0.001, 12.80 + (gs / 430.0) * 0.002), 4326),
                    'Seeded address #' || gs,
                    'Seeded synthetic complaint description for spatial index verification #' || gs,
                    86400,
                    CURRENT_TIMESTAMP + INTERVAL '24 hours',
                    CURRENT_TIMESTAMP,
                    CURRENT_TIMESTAMP
                FROM generate_series(1, 100000) AS gs
                """.formatted(rootCitizenId, potholeCategoryId, deptId, wardId));
        jdbcTemplate.execute("ANALYZE complaints;");

        List<String> dupPlan = jdbcTemplate.queryForList("""
                EXPLAIN (ANALYZE, BUFFERS, FORMAT TEXT)
                SELECT c.id
                FROM complaints c
                WHERE c.category_id = '%s'::uuid
                  AND c.parent_complaint_id IS NULL
                  AND c.status NOT IN ('RESOLVED', 'CLOSED', 'REJECTED')
                  AND ST_DWithin(
                      c.location::geography,
                      ST_SetSRID(ST_MakePoint(80.2700, 13.0800), 4326)::geography,
                      50.0
                  )
                ORDER BY
                  ST_Distance(c.location::geography, ST_SetSRID(ST_MakePoint(80.2700, 13.0800), 4326)::geography) ASC,
                  c.created_at ASC,
                  c.id ASC
                LIMIT 1
                """.formatted(potholeCategoryId), String.class);

        String joinedDupPlan = String.join("\n", dupPlan);
        System.out.println("=== EXPLAIN ANALYZE: Duplicate Search on 100,000 Complaints ===");
        System.out.println(joinedDupPlan);

        assertTrue(joinedDupPlan.contains("idx_complaints_location_geog_gist"),
                "Duplicate search MUST use functional GiST index idx_complaints_location_geog_gist! Plan:\n" + joinedDupPlan);
        assertTrue(joinedDupPlan.contains("Index Scan") || joinedDupPlan.contains("Bitmap Index Scan"),
                "Plan must perform an index scan! Plan:\n" + joinedDupPlan);
        assertFalse(joinedDupPlan.contains("Seq Scan on complaints"),
                "Plan must NOT sequentially scan 100,000 complaints! Plan:\n" + joinedDupPlan);

        // Seed temporary wards (> 1,000 cells) so Postgres planner chooses GiST index scan naturally for ST_Covers
        jdbcTemplate.execute("""
                INSERT INTO wards (id, ward_number, name, boundary, area_sq_km, is_active, is_protected)
                SELECT
                    uuid_generate_v4(),
                    1000 + gs,
                    'Grid Ward ' || gs,
                    ST_Multi(ST_MakeEnvelope(
                        80.00 + (gs % 50) * 0.005,
                        12.80 + (gs / 50) * 0.005,
                        80.00 + (gs % 50) * 0.005 + 0.004,
                        12.80 + (gs / 50) * 0.005 + 0.004,
                        4326
                    )),
                    0.20,
                    TRUE,
                    FALSE
                FROM generate_series(1, 1200) AS gs
                """);
        jdbcTemplate.execute("ANALYZE wards;");

        List<String> wardPlan = jdbcTemplate.queryForList("""
                EXPLAIN (ANALYZE, BUFFERS, FORMAT TEXT)
                SELECT w.*
                FROM wards w
                WHERE w.is_active = TRUE
                  AND w.is_protected = FALSE
                  AND ST_Covers(w.boundary, ST_SetSRID(ST_MakePoint(80.2700, 13.0800), 4326))
                ORDER BY w.ward_number
                LIMIT 1
                """, String.class);

        String joinedWardPlan = String.join("\n", wardPlan);
        System.out.println("=== EXPLAIN ANALYZE: Ward Detection (ST_Covers) ===");
        System.out.println(joinedWardPlan);

        assertTrue(joinedWardPlan.contains("idx_wards_boundary_gist"),
                "Ward detection MUST use GiST index idx_wards_boundary_gist! Plan:\n" + joinedWardPlan);
        assertTrue(joinedWardPlan.contains("Index Scan") || joinedWardPlan.contains("Bitmap Index Scan"),
                "Ward detection plan must use index scan! Plan:\n" + joinedWardPlan);

        // Clean up seeded 100k complaints and temporary wards so remaining tests stay lean
        jdbcTemplate.execute("DELETE FROM wards WHERE ward_number >= 1000");
        jdbcTemplate.execute("DELETE FROM complaints WHERE ticket_no LIKE 'CMP-2025-%'");
    }

    private ComplaintSubmissionResponse submitJson(
            String token,
            UUID categoryId,
            String desc,
            double lat,
            double lng,
            boolean anon,
            String idempotencyKey) throws Exception {
        CreateComplaintRequest req = CreateComplaintRequest.builder()
                .categoryId(categoryId)
                .description(desc)
                .latitude(lat)
                .longitude(lng)
                .accuracyMeters(8.0)
                .address("Test Location Chennai")
                .addressSource(AddressSource.MANUAL)
                .isAnonymous(anon)
                .build();
        MockMultipartFile payload = new MockMultipartFile("payload", "payload.json",
                MediaType.APPLICATION_JSON_VALUE, objectMapper.writeValueAsBytes(req));
        var builder = multipart("/api/complaints").file(payload).header("Authorization", "Bearer " + token);
        if (idempotencyKey != null) {
            builder.header("Idempotency-Key", idempotencyKey);
        }
        MvcResult res = mockMvc.perform(builder)
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readValue(res.getResponse().getContentAsString(), ComplaintSubmissionResponse.class);
    }

    private void seedBaseWards() {
        createWardIfMissing(1, "Central Business Ward (Test)", 80.2500, 13.0600, 80.2900, 13.1000);
        createWardIfMissing(2, "North Residential Ward (Test)", 80.2500, 13.1000, 80.2900, 13.1400);
    }

    private void ensureOverlapWards() {
        createWardIfMissing(10, "Overlap Ward Ten", 80.2200, 13.1500, 80.2300, 13.1600);
        createWardIfMissing(11, "Overlap Ward Eleven", 80.2220, 13.1520, 80.2350, 13.1620);
    }

    private void createWardIfMissing(int wardNumber, String name, double minX, double minY, double maxX, double maxY) {
        if (wardRepository.existsByWardNumber(wardNumber)) {
            return;
        }
        Polygon poly = GF.createPolygon(new Coordinate[]{
                new Coordinate(minX, minY),
                new Coordinate(maxX, minY),
                new Coordinate(maxX, maxY),
                new Coordinate(minX, maxY),
                new Coordinate(minX, minY)
        });
        MultiPolygon mp = GF.createMultiPolygon(new Polygon[]{poly});
        mp.setSRID(4326);
        wardRepository.save(Ward.builder()
                .wardNumber(wardNumber)
                .name(name)
                .boundary(mp)
                .isActive(true)
                .isProtected(false)
                .build());
    }

    private String ensureCitizenAndLogin(String email, String mobile, String password) throws Exception {
        if (userRepository.findByEmailIgnoreCase(email).isEmpty()) {
            userRepository.save(User.builder()
                    .fullName("Citizen " + email)
                    .email(email)
                    .mobile(mobile)
                    .passwordHash(passwordEncoder.encode(password))
                    .role(Role.CITIZEN)
                    .preferredLanguage("en")
                    .isActive(true)
                    .build());
        }
        String loginJson = objectMapper.writeValueAsString(Map.of("identifier", email, "password", password));
        MvcResult res = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode root = objectMapper.readTree(res.getResponse().getContentAsString());
        return root.get("accessToken").asText();
    }
}
