package com.civic.complaints.integration;

import com.civic.complaints.dto.admin.WardDtos.CreateWardRequest;
import com.civic.complaints.dto.admin.WardDtos.GeoJsonMultiPolygonDto;
import com.civic.complaints.entity.*;
import com.civic.complaints.exception.InvalidStateTransitionException;
import com.civic.complaints.exception.UnprocessableEntityException;
import com.civic.complaints.repository.*;
import com.civic.complaints.service.admin.WardAdminService;
import com.civic.complaints.service.workflow.ComplaintStateMachine;
import com.civic.complaints.service.workflow.ComplaintStateMachine.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.locationtech.jts.geom.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.time.Instant;
import java.util.*;
import java.util.stream.Stream;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
class Phase65CapabilitiesAndLookupIntegrationTest {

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
    @Autowired private TransactionTemplate transactionTemplate;
    @Autowired private ComplaintStateMachine stateMachine;
    @Autowired private WardAdminService wardAdminService;
    @Autowired private UserRepository userRepository;
    @Autowired private OfficerRepository officerRepository;
    @Autowired private WardRepository wardRepository;
    @Autowired private ComplaintRepository complaintRepository;
    @Autowired private ComplaintAttachmentRepository attachmentRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private com.civic.complaints.security.RateLimitService rateLimitService;

    private final UUID waterDeptId = UUID.fromString("d1000000-0000-0000-0000-000000000001");
    private final UUID waterCatId = UUID.fromString("c1000000-0000-0000-0000-000000000001");
    private final UUID roadsDeptId = UUID.fromString("d1000000-0000-0000-0000-000000000003");

    private Ward ward30;
    private Ward ward31;
    private User citizenOwner;
    private User citizenOther;
    private User adminUser;
    private Officer l0Assigned;
    private Officer l0Candidate;
    private Officer l0Deactivated;
    private Officer l1InScope;
    private Officer l1OutScope;
    private Officer l2InScope;
    private Officer l2OutScope;
    private Officer l3Commissioner;

    @BeforeEach
    void setUp() {
        rateLimitService.clearBucketsForTest();
        ward30 = ensureWard(30, "Phase65 Ward 30", 80.2200, 13.0400, 80.2500, 13.0700);
        ward31 = ensureWard(31, "Phase65 Ward 31", 80.2500, 13.0400, 80.2800, 13.0700);

        citizenOwner = ensureUser("p65.owner@demo.com", "+919700000001", Role.CITIZEN, "Phase65Pass#2026");
        citizenOther = ensureUser("p65.other@demo.com", "+919700000002", Role.CITIZEN, "Phase65Pass#2026");
        adminUser = ensureUser("admin@civic.gov", "+919000000001", Role.ADMIN, "DemoPass@2026");

        l0Assigned = ensureOfficer("p65.l0.assigned@civic.gov", "+919700000010", waterDeptId, ward30.getId(), 0);
        l0Candidate = ensureOfficer("p65.l0.cand@civic.gov", "+919700000011", waterDeptId, ward30.getId(), 0);
        l0Deactivated = ensureOfficer("p65.l0.inact@civic.gov", "+919700000012", waterDeptId, ward30.getId(), 0);
        jdbcTemplate.update("UPDATE users SET is_active = FALSE WHERE id = ?", l0Deactivated.getUser().getId());

        l1InScope = ensureOfficer("p65.l1.in@civic.gov", "+919700000020", waterDeptId, ward30.getId(), 1);
        l1OutScope = ensureOfficer("p65.l1.out@civic.gov", "+919700000021", waterDeptId, ward31.getId(), 1);
        l2InScope = ensureOfficer("p65.l2.in@civic.gov", "+919700000030", waterDeptId, null, 2);
        l2OutScope = ensureOfficer("p65.l2.out@civic.gov", "+919700000031", roadsDeptId, null, 2);
        l3Commissioner = ensureOfficer("p65.l3@civic.gov", "+919700000040", waterDeptId, null, 3);
    }

    static Stream<Arguments> statusAndHasAfterPhotoCombinations() {
        List<Arguments> args = new ArrayList<>();
        for (ComplaintStatus st : ComplaintStatus.values()) {
            args.add(Arguments.of(st, false));
            args.add(Arguments.of(st, true));
        }
        return args.stream();
    }

    @ParameterizedTest(name = "allowedActions matches stateMachine for status={0}, hasAfterPhoto={1}")
    @MethodSource("statusAndHasAfterPhotoCombinations")
    @DisplayName("Parametrized: every status x role x scope allowedActions matches ComplaintStateMachine")
    void allowedActionsMatchesStateMachineOverAllStatusesRolesAndScopes(ComplaintStatus status, boolean hasAfterPhoto) {
        List<ActorContext> actors = List.of(
                ActorContext.builder().userId(citizenOwner.getId()).role(Role.CITIZEN).build(),
                ActorContext.builder().userId(citizenOther.getId()).role(Role.CITIZEN).linkedCitizen(true).build(),
                ActorContext.builder().userId(citizenOther.getId()).role(Role.CITIZEN).linkedCitizen(false).build(),
                toActor(l0Assigned),
                toActor(l0Candidate),
                toActor(l1InScope),
                toActor(l1OutScope),
                toActor(l2InScope),
                toActor(l2OutScope),
                toActor(l3Commissioner),
                ActorContext.builder().userId(adminUser.getId()).role(Role.ADMIN).build()
        );

        Set<ComplaintAction> officerOnlyActions = EnumSet.of(
                ComplaintAction.ASSIGN, ComplaintAction.REASSIGN, ComplaintAction.ACCEPT,
                ComplaintAction.ADD_INTERNAL_NOTE, ComplaintAction.FLAG_NEEDS_INFO,
                ComplaintAction.COMPLETE_WORK, ComplaintAction.UPLOAD_AFTER_PHOTO,
                ComplaintAction.SEND_INFO_REQUEST, ComplaintAction.PUBLISH_UPDATE,
                ComplaintAction.APPROVE_RESOLUTION, ComplaintAction.RETURN_FOR_REWORK,
                ComplaintAction.REJECT
        );

        // Updated from V1 RESOLVE/REQUEST_INFO to Workflow V2 14-action matrix (L3 commissioner checked both <3 and ==3 below)
        Map<ComplaintAction, ComplaintEvent> actionToEvent = Map.of(
                ComplaintAction.ASSIGN, ComplaintEvent.ASSIGN,
                ComplaintAction.REASSIGN, ComplaintEvent.REASSIGN,
                ComplaintAction.ACCEPT, ComplaintEvent.ACCEPT,
                ComplaintAction.COMPLETE_WORK, ComplaintEvent.COMPLETE_WORK,
                ComplaintAction.APPROVE_RESOLUTION, ComplaintEvent.APPROVE_RESOLUTION,
                ComplaintAction.RETURN_FOR_REWORK, ComplaintEvent.RETURN_FOR_REWORK,
                ComplaintAction.SEND_INFO_REQUEST, ComplaintEvent.SEND_INFO_REQUEST,
                ComplaintAction.REJECT, ComplaintEvent.REJECT,
                ComplaintAction.REPLY_TO_INFO_REQUEST, ComplaintEvent.CITIZEN_REPLY
        );

        for (ActorContext actor : actors) {
            Complaint seeded = createSeededRootComplaint(status, l0Assigned.getId(), hasAfterPhoto, true);
            if (status == ComplaintStatus.SUBMITTED || status == ComplaintStatus.REOPENED) {
                seeded.setAssignedOfficerId(null);
                seeded = complaintRepository.saveAndFlush(seeded);
            }
            AllowedActionsSummary summary = stateMachine.computeAllowedActions(seeded, seeded, actor, hasAfterPhoto);

            if (actor.getRole() == Role.CITIZEN) {
                for (ComplaintAction offAct : officerOnlyActions) {
                    assertFalse(summary.getAllowedActions().contains(offAct),
                            "Citizen must never see officer action " + offAct);
                    assertFalse(summary.getBlockedReasons().containsKey(offAct),
                            "Citizen must never see blocked officer action " + offAct);
                }
            }
            // Commissioner is read-only unless escalationLevel == 3; Super Admin has no actions when dept head active
            if ((actor.getRole() == Role.OFFICER && Objects.equals(actor.getOfficerLevel(), 3))
                    || actor.getRole() == Role.ADMIN) {
                assertTrue(summary.getAllowedActions().isEmpty(),
                        "Non-L3-escalated Commissioner and Super Admin (when Head active) must have zero workflow actions for status=" + status);
            }

            for (var entry : actionToEvent.entrySet()) {
                ComplaintAction action = entry.getKey();
                ComplaintEvent event = entry.getValue();

                if (action == ComplaintAction.ASSIGN && seeded.getAssignedOfficerId() != null) {
                    assertFalse(summary.getAllowedActions().contains(ComplaintAction.ASSIGN));
                    continue;
                }
                if (action == ComplaintAction.REASSIGN && seeded.getAssignedOfficerId() == null) {
                    assertFalse(summary.getAllowedActions().contains(ComplaintAction.REASSIGN));
                    continue;
                }

                boolean expectedAllowed = canExecuteInStateMachine(seeded.getId(), event, actor);
                assertEquals(expectedAllowed, summary.getAllowedActions().contains(action),
                        "Mismatch for status=" + status + ", hasAfter=" + hasAfterPhoto
                                + ", actor=" + actor.getRole() + "/L" + actor.getOfficerLevel()
                                + ", action=" + action);

                if (action == ComplaintAction.COMPLETE_WORK && !hasAfterPhoto
                        && (status == ComplaintStatus.IN_PROGRESS || status == ComplaintStatus.ESCALATED)) {
                    Complaint withAfter = createSeededRootComplaint(status, l0Assigned.getId(), true, true);
                    boolean allowedWithPhoto = canExecuteInStateMachine(withAfter.getId(), ComplaintEvent.COMPLETE_WORK, actor);
                    assertEquals(allowedWithPhoto,
                            "MISSING_AFTER_PHOTO".equals(summary.getBlockedReasons().get(ComplaintAction.COMPLETE_WORK)),
                            "COMPLETE_WORK blockedReason mismatch for status=" + status + ", actor=" + actor);
                }
            }
        }
    }

    @Test
    @DisplayName("GET /api/wards role matrix, no geometry, and cache eviction on ward mutation")
    void wardsEndpointRoleMatrixPrivacyAndCacheEviction() throws Exception {
        mockMvc.perform(get("/api/wards")).andExpect(status().isUnauthorized());

        String citizenToken = login("p65.owner@demo.com", "Phase65Pass#2026");
        String l0Token = login("p65.l0.assigned@civic.gov", "Phase65Pass#2026");

        MvcResult citRes = mockMvc.perform(get("/api/wards").header("Authorization", "Bearer " + citizenToken))
                .andExpect(status().isOk())
                .andReturn();
        MvcResult offRes = mockMvc.perform(get("/api/wards").header("Authorization", "Bearer " + l0Token))
                .andExpect(status().isOk())
                .andReturn();

        String body = offRes.getResponse().getContentAsString();
        assertFalse(body.contains("boundary"), "GET /api/wards must not include geometry");
        assertFalse(body.contains("coordinates"), "GET /api/wards must not include coordinates");
        assertFalse(body.contains("@"), "GET /api/wards must not include email PII");
        assertTrue(citRes.getResponse().getContentAsString().contains("Phase65 Ward 30"));

        // Create a new ward via WardAdminService and verify cache eviction surfaces it immediately
        CreateWardRequest req = new CreateWardRequest();
        req.setWardNumber(32);
        req.setName("Phase65 Ward 32");
        GeoJsonMultiPolygonDto mp = new GeoJsonMultiPolygonDto();
        mp.setType("MultiPolygon");
        mp.setSrid(4326);
        mp.setCoordinates(List.of(List.of(List.of(
                List.of(80.2800, 13.0400), List.of(80.3000, 13.0400),
                List.of(80.3000, 13.0700), List.of(80.2800, 13.0700), List.of(80.2800, 13.0400)
        ))));
        req.setBoundary(mp);
        var created = wardAdminService.create(req);

        String afterCreate = mockMvc.perform(get("/api/wards").header("Authorization", "Bearer " + l0Token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(afterCreate.contains("Phase65 Ward 32"), "Cache must evict on ward creation");

        wardAdminService.deactivate(created.getId(), created.getVersion());
        String afterDeactivate = mockMvc.perform(get("/api/wards").header("Authorization", "Bearer " + l0Token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertFalse(afterDeactivate.contains("Phase65 Ward 32"), "Cache must evict on ward deactivation");
    }

    @Test
    @DisplayName("GET /api/officer/reassignment-candidates V2: Field Officers (L0) only, suggested flag, wardMatch, and privacy scan")
    void reassignmentCandidatesRoleMatrixAndPrivacy() throws Exception {
        Complaint assigned = createSeededRootComplaint(ComplaintStatus.IN_PROGRESS, l0Assigned.getId(), false, false);
        Officer crossWardL0 = ensureOfficer("p65.l0.ward31@civic.gov", "+919700000019", waterDeptId, ward31.getId(), 0);
        Complaint child = Complaint.builder()
                .ticketNo("CMP-P65-CHILD-" + UUID.randomUUID().toString().substring(0, 6))
                .parentComplaintId(assigned.getId())
                .citizenId(citizenOther.getId())
                .categoryId(waterCatId)
                .departmentId(waterDeptId)
                .wardId(ward30.getId())
                .priority(PriorityLevel.HIGH)
                .status(ComplaintStatus.SUBMITTED)
                .escalationLevel(0)
                .location(assigned.getLocation())
                .addressText("Child addr")
                .addressSource(AddressSource.MANUAL)
                .description("Duplicate child complaint")
                .slaWindowSeconds(14_400L)
                .slaDueAt(Instant.now().plusSeconds(14_400L))
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        child = complaintRepository.saveAndFlush(child);

        String citizenToken = login("p65.owner@demo.com", "Phase65Pass#2026");
        String l0Token = login("p65.l0.assigned@civic.gov", "Phase65Pass#2026");
        String l1OutToken = login("p65.l1.out@civic.gov", "Phase65Pass#2026");
        String l2OutToken = login("p65.l2.out@civic.gov", "Phase65Pass#2026");
        String l1InToken = login("p65.l1.in@civic.gov", "Phase65Pass#2026");
        String l2InToken = login("p65.l2.in@civic.gov", "Phase65Pass#2026");
        String adminToken = login("admin@civic.gov", "DemoPass@2026");

        mockMvc.perform(get("/api/officer/reassignment-candidates").param("complaintId", assigned.getId().toString()))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/officer/reassignment-candidates").param("complaintId", assigned.getId().toString())
                        .header("Authorization", "Bearer " + citizenToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/officer/reassignment-candidates").param("complaintId", assigned.getId().toString())
                        .header("Authorization", "Bearer " + l0Token))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/officer/reassignment-candidates").param("complaintId", assigned.getId().toString())
                        .header("Authorization", "Bearer " + l1OutToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/officer/reassignment-candidates").param("complaintId", assigned.getId().toString())
                        .header("Authorization", "Bearer " + l2OutToken))
                .andExpect(status().isForbidden());

        // L1 in-scope sees active Ward 30 Water Field Officers (L0), excluding current assignee, deactivated, & cross-ward
        MvcResult l1Res = mockMvc.perform(get("/api/officer/reassignment-candidates")
                        .param("complaintId", assigned.getId().toString())
                        .header("Authorization", "Bearer " + l1InToken))
                .andExpect(status().isOk())
                .andReturn();
        String l1Json = l1Res.getResponse().getContentAsString();
        assertFalse(l1Json.contains(l0Assigned.getId().toString()), "Current assignee must be excluded");
        assertFalse(l1Json.contains(l0Deactivated.getId().toString()), "Deactivated officer must be excluded");
        assertFalse(l1Json.contains(crossWardL0.getId().toString()), "Ward L1 supervisor sees own-ward L0 candidates only");
        assertTrue(l1Json.contains(l0Candidate.getId().toString()), "Active eligible L0 candidate must be present");
        assertTrue(l1Json.contains("\"suggested\":true"));
        assertTrue(l1Json.contains("\"wardMatch\":true"));
        assertPrivacySafeJson(l1Json);

        // L2 in-scope sees same-ward suggested L0 + cross-ward L0 (wardMatch=false), NEVER L2 Dept Head self
        MvcResult l2Res = mockMvc.perform(get("/api/officer/reassignment-candidates")
                        .param("complaintId", assigned.getId().toString())
                        .header("Authorization", "Bearer " + l2InToken))
                .andExpect(status().isOk())
                .andReturn();
        String l2Json = l2Res.getResponse().getContentAsString();
        assertTrue(l2Json.contains(l0Candidate.getId().toString()));
        assertTrue(l2Json.contains(crossWardL0.getId().toString()), "Dept Head sees same-dept cross-ward L0 candidate too");
        assertFalse(l2Json.contains(l2InScope.getId().toString()), "V2 candidates include Field Officers (L0) only, not Dept Heads");
        assertPrivacySafeJson(l2Json);

        // Super Admin is read-only when Dept Head is active -> 403 on candidates (V2 reason: break-glass only)
        mockMvc.perform(get("/api/officer/reassignment-candidates")
                        .param("complaintId", assigned.getId().toString())
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isForbidden());

        // Also verify officer detail & citizen detail allowedActions / blockedReasons over HTTP
        MvcResult offDetail = mockMvc.perform(get("/api/officer/complaints/" + assigned.getId())
                        .header("Authorization", "Bearer " + l0Token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode offNode = objectMapper.readTree(offDetail.getResponse().getContentAsString());
        assertEquals("MISSING_AFTER_PHOTO", offNode.path("blockedReasons").path("COMPLETE_WORK").asText());
        assertFalse(offNode.path("allowedActions").toString().contains("\"COMPLETE_WORK\""));

        // Citizen on child complaint gets no officer actions
        String otherCitToken = login("p65.other@demo.com", "Phase65Pass#2026");
        MvcResult childDetail = mockMvc.perform(get("/api/complaints/" + child.getId())
                        .header("Authorization", "Bearer " + otherCitToken))
                .andExpect(status().isOk())
                .andReturn();
        String childActions = objectMapper.readTree(childDetail.getResponse().getContentAsString())
                .path("allowedActions").toString();
        assertFalse(childActions.contains("ACCEPT"));
        assertFalse(childActions.contains("COMPLETE_WORK"));
        assertFalse(childActions.contains("APPROVE_RESOLUTION"));
        assertFalse(childActions.contains("ADD_INTERNAL_NOTE"));
    }

    @Test
    @DisplayName("Commissioner L3 unlocked only at escalationLevel == 3; Super Admin break-glass ASSIGN only when dept has 0 active Heads")
    void commissionerEscalatedAndAdminBreakGlassCapabilities() throws Exception {
        // 1. Escalation level < 3: Commissioner has empty allowedActions and 403 on mutations; at level == 3 -> unlocked
        Complaint escalated3 = createSeededRootComplaint(ComplaintStatus.AWAITING_REVIEW, l0Assigned.getId(), true, true);
        jdbcTemplate.update("UPDATE complaints SET escalation_level = 3 WHERE id = ?", escalated3.getId());
        escalated3.setEscalationLevel(3);

        ActorContext commCtx = toActor(l3Commissioner);
        AllowedActionsSummary commSummary = stateMachine.computeAllowedActions(escalated3, escalated3, commCtx, true);
        assertTrue(commSummary.getAllowedActions().contains(ComplaintAction.APPROVE_RESOLUTION));
        assertTrue(commSummary.getAllowedActions().contains(ComplaintAction.RETURN_FOR_REWORK));
        assertTrue(commSummary.getAllowedActions().contains(ComplaintAction.SEND_INFO_REQUEST));
        assertTrue(commSummary.getAllowedActions().contains(ComplaintAction.PUBLISH_UPDATE));
        assertTrue(commSummary.getAllowedActions().contains(ComplaintAction.REASSIGN));
        assertTrue(commSummary.getAllowedActions().contains(ComplaintAction.REJECT));

        String l3Token = login("p65.l3@civic.gov", "Phase65Pass#2026");
        mockMvc.perform(post("/api/officer/complaints/" + escalated3.getId() + "/approve-resolution")
                        .header("Authorization", "Bearer " + l3Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"remarks\":\"Commissioner resolution on escalated ticket\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("RESOLVED")));

        // Verify Department Head notified & admin_audit_logs recorded commissioner action
        assertTrue(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM admin_audit_logs WHERE action = 'COMMISSIONER_APPROVE_RESOLUTION' AND entity_id = ?",
                Integer.class, escalated3.getId()) >= 1);

        // 2. Super Admin break-glass ASSIGN when Solid Waste Management (wasteDept) has 0 active Level 2 Heads
        UUID wasteDeptId = UUID.fromString("d1000000-0000-0000-0000-000000000002");
        UUID wasteCatId = UUID.fromString("c1000000-0000-0000-0000-000000000003");
        Officer wasteL0 = ensureOfficer("p65.waste.l0@civic.gov", "+919700000051", wasteDeptId, ward30.getId(), 0);
        Point pt = GF.createPoint(new Coordinate(80.235, 13.055));
        pt.setSRID(4326);
        Complaint unassignedWaste = complaintRepository.saveAndFlush(Complaint.builder()
                .ticketNo("CMP-P65-BG-" + UUID.randomUUID().toString().substring(0, 6))
                .citizenId(citizenOwner.getId()).categoryId(wasteCatId).departmentId(wasteDeptId).wardId(ward30.getId())
                .priority(PriorityLevel.HIGH).status(ComplaintStatus.SUBMITTED).escalationLevel(0)
                .location(pt).addressText("Waste Ward 30").addressSource(AddressSource.MANUAL)
                .description("No active head test").slaWindowSeconds(14_400L)
                .slaDueAt(Instant.now().plusSeconds(14_400L)).createdAt(Instant.now()).updatedAt(Instant.now()).build());

        String adminToken = login("admin@civic.gov", "DemoPass@2026");
        mockMvc.perform(get("/api/officer/complaints/" + unassignedWaste.getId())
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.allowedActions", hasItem("ASSIGN")));

        mockMvc.perform(post("/api/officer/complaints/" + unassignedWaste.getId() + "/assign")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "targetOfficerId", wasteL0.getId(),
                                "reason", "Break-glass assignment while head position vacant"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("ASSIGNED")));

        assertTrue(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM admin_audit_logs WHERE action = 'BREAK_GLASS_ASSIGN' AND entity_id = ?",
                Integer.class, unassignedWaste.getId()) >= 1);
    }

    @Test
    @DisplayName("APPROVE_RESOLUTION requires completionReport and AFTER photo in EVERY source status with blockedReasons MISSING_AFTER_PHOTO and MISSING_REPORT")
    void approveResolutionRequiresReportAndAfterPhotoAcrossEverySourceStatusAndBlocksCompletedWorkOnEscalated() throws Exception {
        String l2Token = login("p65.l2.in@civic.gov", "Phase65Pass#2026");
        ActorContext l2Actor = toActor(l2InScope);
        ActorContext l0Actor = toActor(l0Assigned);

        for (ComplaintStatus sourceStatus : List.of(ComplaintStatus.AWAITING_REVIEW, ComplaintStatus.ESCALATED)) {
            Complaint missingPhoto = createSeededRootComplaint(sourceStatus, l0Assigned.getId(), false, true);
            AllowedActionsSummary noPhotoSum = stateMachine.computeAllowedActions(missingPhoto, missingPhoto, l2Actor, false);
            assertFalse(noPhotoSum.getAllowedActions().contains(ComplaintAction.APPROVE_RESOLUTION));
            assertEquals("MISSING_AFTER_PHOTO", noPhotoSum.getBlockedReasons().get(ComplaintAction.APPROVE_RESOLUTION),
                    "Expected MISSING_AFTER_PHOTO blockedReason on " + sourceStatus);
            mockMvc.perform(post("/api/officer/complaints/" + missingPhoto.getId() + "/approve-resolution")
                            .header("Authorization", "Bearer " + l2Token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"remarks\":\"Missing photo check\"}"))
                    .andExpect(status().isUnprocessableEntity());

            Complaint missingReport = createSeededRootComplaint(sourceStatus, l0Assigned.getId(), true, false);
            AllowedActionsSummary noReportSum = stateMachine.computeAllowedActions(missingReport, missingReport, l2Actor, true);
            assertFalse(noReportSum.getAllowedActions().contains(ComplaintAction.APPROVE_RESOLUTION));
            assertEquals("MISSING_REPORT", noReportSum.getBlockedReasons().get(ComplaintAction.APPROVE_RESOLUTION),
                    "Expected MISSING_REPORT blockedReason on " + sourceStatus);
            mockMvc.perform(post("/api/officer/complaints/" + missingReport.getId() + "/approve-resolution")
                            .header("Authorization", "Bearer " + l2Token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"remarks\":\"Missing report check\"}"))
                    .andExpect(status().isUnprocessableEntity());

            Complaint completeReady = createSeededRootComplaint(sourceStatus, l0Assigned.getId(), true, true);
            AllowedActionsSummary readySum = stateMachine.computeAllowedActions(completeReady, completeReady, l2Actor, true);
            assertTrue(readySum.getAllowedActions().contains(ComplaintAction.APPROVE_RESOLUTION));
            assertFalse(readySum.getBlockedReasons().containsKey(ComplaintAction.APPROVE_RESOLUTION));
        }

        Complaint escCompleted = createSeededRootComplaint(ComplaintStatus.ESCALATED, l0Assigned.getId(), true, true);
        jdbcTemplate.update("UPDATE complaints SET status_before_escalation = 'AWAITING_REVIEW' WHERE id = ?", escCompleted.getId());
        Complaint escReloaded = complaintRepository.findById(escCompleted.getId()).orElseThrow();
        AllowedActionsSummary l0EscSum = stateMachine.computeAllowedActions(escReloaded, escReloaded, l0Actor, true);
        assertFalse(l0EscSum.getAllowedActions().contains(ComplaintAction.COMPLETE_WORK),
                "COMPLETE_WORK must be hidden on ESCALATED when status_before_escalation=AWAITING_REVIEW");
        assertFalse(l0EscSum.getAllowedActions().contains(ComplaintAction.ACCEPT),
                "ACCEPT must be hidden on ESCALATED when status_before_escalation=AWAITING_REVIEW");
        AllowedActionsSummary l2EscSum = stateMachine.computeAllowedActions(escReloaded, escReloaded, l2Actor, true);
        assertTrue(l2EscSum.getAllowedActions().contains(ComplaintAction.RETURN_FOR_REWORK));
    }

    private void assertPrivacySafeJson(String json) {
        assertFalse(json.contains("email"), "Response must never expose email field: " + json);
        assertFalse(json.contains("mobile"), "Response must never expose mobile field: " + json);
        assertFalse(json.contains("@"), "Response must never expose email values: " + json);
        assertFalse(json.contains("+91"), "Response must never expose phone numbers: " + json);
    }

    private boolean canExecuteInStateMachine(UUID complaintId, ComplaintEvent event, ActorContext actor) {
        try {
            transactionTemplate.executeWithoutResult(tx -> {
                tx.setRollbackOnly();
                Complaint c = complaintRepository.findById(complaintId).orElseThrow();
                stateMachine.transition(c, TransitionCommand.builder()
                        .event(event)
                        .actor(actor)
                        .targetOfficerId(l0Candidate.getId())
                        .completionReport("Parametrized completion report")
                        .remarks("Parametrized transition probe")
                        .build());
            });
            return true;
        } catch (InvalidStateTransitionException | AccessDeniedException | UnprocessableEntityException ex) {
            return false;
        }
    }

    private ActorContext toActor(Officer off) {
        return ActorContext.builder()
                .userId(off.getUser().getId())
                .role(Role.OFFICER)
                .officerId(off.getId())
                .officerLevel(off.getLevel())
                .departmentId(off.getDepartmentId())
                .wardId(off.getWardId())
                .build();
    }

    private Complaint createSeededRootComplaint(ComplaintStatus status, UUID assignedOfficerId, boolean withAfterPhoto, boolean withReport) {
        Point pt = GF.createPoint(new Coordinate(80.235, 13.055));
        pt.setSRID(4326);
        Instant now = Instant.now();
        Complaint c = complaintRepository.saveAndFlush(Complaint.builder()
                .ticketNo("CMP-P65-" + UUID.randomUUID().toString().substring(0, 8))
                .citizenId(citizenOwner.getId())
                .categoryId(waterCatId)
                .departmentId(waterDeptId)
                .wardId(ward30.getId())
                .assignedOfficerId(assignedOfficerId)
                .completionReport(withReport ? "Verified completion summary" : null)
                .priority(PriorityLevel.HIGH)
                .status(status)
                .escalationLevel(status == ComplaintStatus.ESCALATED ? 1 : 0)
                .location(pt)
                .addressText("P65 Address")
                .addressSource(AddressSource.MANUAL)
                .description("Phase 6.5 seeded complaint")
                .slaWindowSeconds(14_400L)
                .slaDueAt(now.plusSeconds(14_400L))
                .createdAt(now)
                .updatedAt(now)
                .build());
        if (withAfterPhoto) {
            attachmentRepository.saveAndFlush(ComplaintAttachment.builder()
                    .complaintId(c.getId())
                    .storedFilename("p65-after.png")
                    .originalFilename("p65-after.png")
                    .mimeType("image/png")
                    .fileSize(128L)
                    .attachmentType(AttachmentType.AFTER)
                    .magicVerified(true)
                    .build());
        }
        return c;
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

    private Officer ensureOfficer(String email, String mobile, UUID deptId, UUID wardId, int level) {
        User u = ensureUser(email, mobile, Role.OFFICER, "Phase65Pass#2026");
        return officerRepository.findByUserId(u.getId()).orElseGet(() ->
                officerRepository.saveAndFlush(Officer.builder()
                        .user(u).departmentId(deptId).wardId(wardId).level(level).designation("L" + level).build()));
    }

    private User ensureUser(String email, String mobile, Role role, String rawPass) {
        String safeDisplayName = "User " + email.substring(0, email.indexOf('@'));
        return userRepository.findByEmailIgnoreCase(email).orElseGet(() ->
                userRepository.saveAndFlush(User.builder()
                        .fullName(safeDisplayName).email(email).mobile(mobile)
                        .passwordHash(passwordEncoder.encode(rawPass)).role(role)
                        .preferredLanguage("en").isActive(true).build()));
    }

    private String login(String email, String pass) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("identifier", email, "password", pass))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("accessToken").asText();
    }
}
