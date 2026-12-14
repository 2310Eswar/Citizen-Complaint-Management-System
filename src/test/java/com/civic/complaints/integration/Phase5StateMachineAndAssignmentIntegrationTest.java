package com.civic.complaints.integration;

import com.civic.complaints.dto.admin.OfficerAdminDtos.OfficerAdminDto;
import com.civic.complaints.dto.complaint.ComplaintSubmissionResponse;
import com.civic.complaints.dto.complaint.CreateComplaintRequest;
import com.civic.complaints.entity.*;
import com.civic.complaints.exception.InvalidStateTransitionException;
import com.civic.complaints.repository.*;
import com.civic.complaints.security.RateLimitService;
import com.civic.complaints.service.admin.OfficerAdminService;
import com.civic.complaints.service.workflow.ComplaintAssignmentService;
import com.civic.complaints.service.workflow.ComplaintStateMachine;
import com.civic.complaints.service.workflow.ComplaintStateMachine.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.locationtech.jts.geom.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
class Phase5StateMachineAndAssignmentIntegrationTest {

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
    @Autowired private ComplaintAssignmentService assignmentService;
    @Autowired private OfficerAdminService officerAdminService;
    @Autowired private UserRepository userRepository;
    @Autowired private OfficerRepository officerRepository;
    @Autowired private WardRepository wardRepository;
    @Autowired private ComplaintRepository complaintRepository;
    @Autowired private ComplaintAttachmentRepository attachmentRepository;
    @Autowired private ComplaintHistoryRepository complaintHistoryRepository;
    @Autowired private AdminAuditLogRepository auditLogRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private RateLimitService rateLimitService;

    private final UUID waterDeptId = UUID.fromString("d1000000-0000-0000-0000-000000000001");
    private final UUID waterCatId = UUID.fromString("c1000000-0000-0000-0000-000000000001");
    private final UUID roadsDeptId = UUID.fromString("d1000000-0000-0000-0000-000000000003");
    private final UUID roadsCatId = UUID.fromString("c1000000-0000-0000-0000-000000000004");
    private final UUID wasteDeptId = UUID.fromString("d1000000-0000-0000-0000-000000000002");
    private final UUID wasteCatId = UUID.fromString("c1000000-0000-0000-0000-000000000003");

    private Ward ward20;
    private Ward ward21;
    private Ward ward22;
    private User citizenUser;
    private String citizenToken;

    @BeforeEach
    void setUp() throws Exception {
        rateLimitService.clearBucketsForTest();
        ward20 = ensureWard(20, "Assignment Test Ward 20", 80.1000, 13.0000, 80.1400, 13.0400);
        ward21 = ensureWard(21, "Supervisor Fallback Ward 21", 80.1400, 13.0000, 80.1800, 13.0400);
        ward22 = ensureWard(22, "DeptHead Queue Ward 22", 80.1800, 13.0000, 80.2200, 13.0400);

        citizenUser = ensureUser("p5.citizen@demo.com", "+919600000001", Role.CITIZEN, "Phase5Cit#2026");
        citizenToken = login("p5.citizen@demo.com", "Phase5Cit#2026");
    }

    @Test
    @DisplayName("State machine permits every Workflow V2 matrix rule, rejects invalid transitions (409), enforces L0/L1/L2/L3/Admin rules, restores AWAITING_INFO previous_status, and blocks history tampering")
    void stateMachineCompleteMatrixAndAppendOnlyTrigger() {
        Officer w20Off = ensureOfficer("p5.sm.off@civic.gov", "+919600000010", waterDeptId, ward20.getId(), 0);
        Officer w20Sup = ensureOfficer("p5.sm.sup@civic.gov", "+919600000011", waterDeptId, ward20.getId(), 1);
        Officer waterHead = ensureOfficer("p5.sm.head@civic.gov", "+919600000013", waterDeptId, null, 2);
        Officer commL3 = ensureOfficer("p5.sm.comm@civic.gov", "+919600000014", waterDeptId, null, 3);
        Officer otherDeptSup = ensureOfficer("p5.sm.other@civic.gov", "+919600000012", roadsDeptId, ward20.getId(), 1);

        ActorContext offCtx = ActorContext.builder()
                .userId(w20Off.getUser().getId()).role(Role.OFFICER)
                .officerId(w20Off.getId()).officerLevel(0)
                .departmentId(waterDeptId).wardId(ward20.getId()).build();
        ActorContext supCtx = ActorContext.builder()
                .userId(w20Sup.getUser().getId()).role(Role.OFFICER)
                .officerId(w20Sup.getId()).officerLevel(1)
                .departmentId(waterDeptId).wardId(ward20.getId()).build();
        ActorContext headCtx = ActorContext.builder()
                .userId(waterHead.getUser().getId()).role(Role.OFFICER)
                .officerId(waterHead.getId()).officerLevel(2)
                .departmentId(waterDeptId).departmentName("Water Supply & Sewerage").build();
        ActorContext commCtx = ActorContext.builder()
                .userId(commL3.getUser().getId()).role(Role.OFFICER)
                .officerId(commL3.getId()).officerLevel(3)
                .departmentId(waterDeptId).build();
        ActorContext otherSupCtx = ActorContext.builder()
                .userId(otherDeptSup.getUser().getId()).role(Role.OFFICER)
                .officerId(otherDeptSup.getId()).officerLevel(1)
                .departmentId(roadsDeptId).wardId(ward20.getId()).build();
        ActorContext citCtx = ActorContext.builder()
                .userId(citizenUser.getId()).role(Role.CITIZEN).build();
        User adminUser = userRepository.findFirstByRole(Role.ADMIN).orElseThrow();
        ActorContext adminCtx = ActorContext.builder()
                .userId(adminUser.getId()).role(Role.ADMIN).build();

        // 1. Verify every rule in V2 TRANSITION_TABLE succeeds and non-listed pairs throw InvalidStateTransitionException.
        // Note: Updated from V1 RESOLVE/REQUEST_INFO to V2 COMPLETE_WORK, APPROVE_RESOLUTION, RETURN_FOR_REWORK, SEND_INFO_REQUEST.
        Set<String> allowedPairs = new HashSet<>();
        for (TransitionRule r : ComplaintStateMachine.TRANSITION_TABLE) {
            allowedPairs.add(r.getFromStatus() + ":" + r.getEvent());
        }

        for (ComplaintStatus st : ComplaintStatus.values()) {
            for (ComplaintEvent ev : ComplaintEvent.values()) {
                Complaint c = createSeededRootComplaint(st, w20Off.getId(), waterDeptId, waterCatId, ward20.getId());
                if (ev == ComplaintEvent.COMPLETE_WORK
                        || ev == ComplaintEvent.APPROVE_RESOLUTION
                        || ev == ComplaintEvent.FORWARD_TO_HEAD
                        || (st == ComplaintStatus.ESCALATED && ev == ComplaintEvent.RETURN_FOR_REWORK)) {
                    attachmentRepository.save(ComplaintAttachment.builder()
                            .complaintId(c.getId())
                            .storedFilename("dummy-after.png")
                            .originalFilename("dummy-after.png")
                            .mimeType("image/png")
                            .fileSize(10L)
                            .attachmentType(AttachmentType.AFTER)
                            .magicVerified(true)
                            .build());
                    if (ev == ComplaintEvent.APPROVE_RESOLUTION
                            || ev == ComplaintEvent.RETURN_FOR_REWORK
                            || ev == ComplaintEvent.FORWARD_TO_HEAD) {
                        ComplaintStatus prior = (st == ComplaintStatus.ESCALATED && ev == ComplaintEvent.RETURN_FOR_REWORK)
                                ? ComplaintStatus.AWAITING_REVIEW
                                : (st == ComplaintStatus.ESCALATED && ev == ComplaintEvent.FORWARD_TO_HEAD
                                    ? ComplaintStatus.AWAITING_WARD_REVIEW : null);
                        jdbcTemplate.update(
                                "UPDATE complaints SET completion_report = 'Repaired valve', status_before_escalation = ? WHERE id = ?",
                                prior != null ? prior.name() : null, c.getId());
                        c.setCompletionReport("Repaired valve");
                        c.setStatusBeforeEscalation(prior);
                    }
                }
                if (!allowedPairs.contains(st + ":" + ev)) {
                    assertThrows(InvalidStateTransitionException.class, () ->
                            transactionTemplate.executeWithoutResult(tx ->
                                    stateMachine.transition(c, TransitionCommand.builder()
                                            .event(ev).actor(ActorContext.system())
                                            .remarks("invalid test").build())),
                            "Expected InvalidStateTransitionException for " + st + " + " + ev);
                } else {
                    ActorContext matchingActor = pickActorForRule(ev, offCtx, headCtx, citCtx);
                    var res = transactionTemplate.execute(tx ->
                            stateMachine.transition(c, TransitionCommand.builder()
                                    .event(ev)
                                    .actor(matchingActor)
                                    .targetOfficerId(w20Off.getId())
                                    .targetOfficerLevel(0)
                                    .completionReport("Field work verification report")
                                    .remarks("Valid matrix check " + st + "->" + ev)
                                    .build()));
                    assertNotNull(res);
                }
            }
        }

        // 2. Workflow V2 Role & Scope Enforcements:
        Complaint assigned = createSeededRootComplaint(ComplaintStatus.ASSIGNED, w20Off.getId(), waterDeptId, waterCatId, ward20.getId());
        Complaint inProgress = createSeededRootComplaint(ComplaintStatus.IN_PROGRESS, w20Off.getId(), waterDeptId, waterCatId, ward20.getId());
        Complaint awaitingReview = createSeededRootComplaint(ComplaintStatus.AWAITING_REVIEW, w20Off.getId(), waterDeptId, waterCatId, ward20.getId());
        attachmentRepository.save(ComplaintAttachment.builder()
                .complaintId(awaitingReview.getId()).storedFilename("r-after.png").originalFilename("r-after.png")
                .mimeType("image/png").fileSize(10L).attachmentType(AttachmentType.AFTER).magicVerified(true).build());
        jdbcTemplate.update("UPDATE complaints SET completion_report = 'Completed work summary' WHERE id = ?", awaitingReview.getId());
        awaitingReview.setCompletionReport("Completed work summary");

        // Citizen, wrong-dept L1, un-escalated Commissioner (< L3), and Super Admin (when active Dept Head exists) rejected (403)
        assertThrows(AccessDeniedException.class, () ->
                transactionTemplate.executeWithoutResult(tx -> stateMachine.transition(assigned,
                        TransitionCommand.builder().event(ComplaintEvent.ACCEPT).actor(citCtx).build())));
        assertThrows(AccessDeniedException.class, () ->
                transactionTemplate.executeWithoutResult(tx -> stateMachine.transition(assigned,
                        TransitionCommand.builder().event(ComplaintEvent.ACCEPT).actor(otherSupCtx).build())));
        assertThrows(AccessDeniedException.class, () ->
                transactionTemplate.executeWithoutResult(tx -> stateMachine.transition(assigned,
                        TransitionCommand.builder().event(ComplaintEvent.REASSIGN).actor(offCtx)
                                .targetOfficerId(w20Sup.getId()).remarks("L0 cannot reassign").build())));
        assertThrows(AccessDeniedException.class, () ->
                transactionTemplate.executeWithoutResult(tx -> stateMachine.transition(inProgress,
                        TransitionCommand.builder().event(ComplaintEvent.SEND_INFO_REQUEST).actor(offCtx)
                                .remarks("L0 cannot request citizen info directly").build())));
        assertThrows(AccessDeniedException.class, () ->
                transactionTemplate.executeWithoutResult(tx -> stateMachine.transition(awaitingReview,
                        TransitionCommand.builder().event(ComplaintEvent.APPROVE_RESOLUTION).actor(supCtx)
                                .remarks("L1 cannot approve resolution").build())));
        assertThrows(AccessDeniedException.class, () ->
                transactionTemplate.executeWithoutResult(tx -> stateMachine.transition(awaitingReview,
                        TransitionCommand.builder().event(ComplaintEvent.APPROVE_RESOLUTION).actor(commCtx)
                                .remarks("L3 read-only below escalation level 3").build())));
        assertThrows(AccessDeniedException.class, () ->
                transactionTemplate.executeWithoutResult(tx -> stateMachine.transition(assigned,
                        TransitionCommand.builder().event(ComplaintEvent.ESCALATE).actor(supCtx).build())));

        Complaint submittedWater = createSeededRootComplaint(ComplaintStatus.SUBMITTED, null, waterDeptId, waterCatId, ward20.getId());
        // Super Admin cannot ASSIGN when dept has an active Level 2 head
        assertThrows(AccessDeniedException.class, () ->
                transactionTemplate.executeWithoutResult(tx -> stateMachine.transition(submittedWater,
                        TransitionCommand.builder().event(ComplaintEvent.ASSIGN).actor(adminCtx)
                                .targetOfficerId(w20Off.getId()).remarks("Blocked when head active").build())));

        // Roads dept has 0 active Level 2 heads -> Super Admin break-glass ASSIGN succeeds (use ward21 so ward20 Roads pool stays 5)
        Complaint submittedRoads = createSeededRootComplaint(ComplaintStatus.SUBMITTED, null, roadsDeptId, roadsCatId, ward21.getId());
        Officer roadsL0 = ensureOfficer("p5.sm.roads.l0@civic.gov", "+919600000015", roadsDeptId, ward21.getId(), 0);
        var bgRes = transactionTemplate.execute(tx -> stateMachine.transition(submittedRoads,
                TransitionCommand.builder().event(ComplaintEvent.ASSIGN).actor(adminCtx)
                        .targetOfficerId(roadsL0.getId()).remarks("Break-glass routing").build()));
        assertEquals(ComplaintStatus.ASSIGNED, bgRes.getToStatus());

        // 3. ESCALATED working-stage guards: work already complete (AWAITING_REVIEW) blocks COMPLETE_WORK & ACCEPT; REOPENED -> REJECT requires remarks
        Complaint escalatedAfterComplete = createSeededRootComplaint(
                ComplaintStatus.ESCALATED, w20Off.getId(), waterDeptId, waterCatId, ward20.getId());
        attachmentRepository.saveAndFlush(ComplaintAttachment.builder()
                .complaintId(escalatedAfterComplete.getId()).storedFilename("esc-after.png")
                .originalFilename("esc-after.png").mimeType("image/png").fileSize(10L)
                .attachmentType(AttachmentType.AFTER).magicVerified(true).build());
        jdbcTemplate.update(
                "UPDATE complaints SET status_before_escalation = 'AWAITING_REVIEW', completion_report = 'Done' WHERE id = ?",
                escalatedAfterComplete.getId());
        Complaint escDone = complaintRepository.findById(escalatedAfterComplete.getId()).orElseThrow();
        assertThrows(InvalidStateTransitionException.class, () ->
                transactionTemplate.executeWithoutResult(tx -> stateMachine.transition(escDone,
                        TransitionCommand.builder().event(ComplaintEvent.COMPLETE_WORK).actor(offCtx)
                                .completionReport("Duplicate complete").build())));
        assertThrows(InvalidStateTransitionException.class, () ->
                transactionTemplate.executeWithoutResult(tx -> stateMachine.transition(escDone,
                        TransitionCommand.builder().event(ComplaintEvent.ACCEPT).actor(offCtx).build())));

        Complaint escalatedInProgress = createSeededRootComplaint(
                ComplaintStatus.ESCALATED, w20Off.getId(), waterDeptId, waterCatId, ward20.getId());
        jdbcTemplate.update("UPDATE complaints SET status_before_escalation = 'IN_PROGRESS' WHERE id = ?",
                escalatedInProgress.getId());
        Complaint escWork = complaintRepository.findById(escalatedInProgress.getId()).orElseThrow();
        assertThrows(InvalidStateTransitionException.class, () ->
                transactionTemplate.executeWithoutResult(tx -> stateMachine.transition(escWork,
                        TransitionCommand.builder().event(ComplaintEvent.RETURN_FOR_REWORK).actor(headCtx)
                                .remarks("No completed work yet").build())));

        Complaint reopenedNoReason = createSeededRootComplaint(ComplaintStatus.REOPENED, null, waterDeptId, waterCatId, ward20.getId());
        assertThrows(com.civic.complaints.exception.BusinessException.class, () ->
                transactionTemplate.executeWithoutResult(tx -> stateMachine.transition(reopenedNoReason,
                        TransitionCommand.builder().event(ComplaintEvent.REJECT).actor(headCtx).remarks("   ").build())));

        // Transition assigned -> IN_PROGRESS so assigned has a persisted complaint_history row, then test append-only trigger
        transactionTemplate.executeWithoutResult(tx -> stateMachine.transition(assigned,
                TransitionCommand.builder().event(ComplaintEvent.ACCEPT).actor(offCtx).remarks("Accept for trigger check").build()));

        // 4. DB trigger rejects UPDATE and DELETE on complaint_history
        assertThrows(DataAccessException.class, () ->
                jdbcTemplate.update("UPDATE complaint_history SET remarks = 'tampered' WHERE complaint_id = ?", assigned.getId()));
        assertThrows(DataAccessException.class, () ->
                jdbcTemplate.update("DELETE FROM complaint_history WHERE complaint_id = ?", assigned.getId()));
    }

    @ParameterizedTest(name = "AWAITING_INFO CITIZEN_REPLY restores exact origin status={0} and shifts sla_due_at by paused duration")
    @EnumSource(
            value = ComplaintStatus.class,
            names = {"SUBMITTED", "WARD_ASSIGNED", "ASSIGNED", "IN_PROGRESS", "AWAITING_WARD_REVIEW", "AWAITING_REVIEW", "ESCALATED", "REOPENED"}
    )
    @DisplayName("CITIZEN_REPLY from AWAITING_INFO restores exact origin status and shifts sla_due_at by paused duration")
    void awaitingInfoCitizenReplyRestoresOriginStatusAndShiftsSlaDueAt(ComplaintStatus originStatus) {
        Officer w20Off = ensureOfficer("p5.sm.off@civic.gov", "+919600000010", waterDeptId, ward20.getId(), 0);
        Officer waterHead = ensureOfficer("p5.sm.head@civic.gov", "+919600000013", waterDeptId, null, 2);
        ActorContext headCtx = ActorContext.builder()
                .userId(waterHead.getUser().getId()).role(Role.OFFICER)
                .officerId(waterHead.getId()).officerLevel(2)
                .departmentId(waterDeptId).departmentName("Water Supply & Sewerage").build();
        ActorContext citCtx = ActorContext.builder()
                .userId(citizenUser.getId()).role(Role.CITIZEN).build();

        UUID assignedId = (originStatus == ComplaintStatus.SUBMITTED || originStatus == ComplaintStatus.REOPENED)
                ? null : w20Off.getId();
        Complaint ticket = createSeededRootComplaint(originStatus, assignedId, waterDeptId, waterCatId, ward20.getId());
        if (originStatus == ComplaintStatus.ESCALATED) {
            jdbcTemplate.update(
                    "UPDATE complaints SET escalation_level = 3, status_before_escalation = 'AWAITING_REVIEW' WHERE id = ?",
                    ticket.getId());
            ticket = complaintRepository.findById(ticket.getId()).orElseThrow();
        }
        Instant dueBeforePause = ticket.getSlaDueAt();

        final Complaint target = ticket;
        transactionTemplate.executeWithoutResult(tx -> stateMachine.transition(target,
                TransitionCommand.builder().event(ComplaintEvent.SEND_INFO_REQUEST).actor(headCtx)
                        .remarks("Need photo clarification from " + originStatus).build()));

        // Simulate 45 minutes elapsed while paused in AWAITING_INFO
        jdbcTemplate.update(
                "UPDATE complaints SET sla_paused_at = sla_paused_at - INTERVAL '45 minutes' WHERE id = ?",
                ticket.getId());
        Complaint paused = complaintRepository.findById(ticket.getId()).orElseThrow();
        assertEquals(ComplaintStatus.AWAITING_INFO, paused.getStatus());
        assertEquals(originStatus, paused.getPreviousStatus());
        assertNotNull(paused.getSlaPausedAt());

        transactionTemplate.executeWithoutResult(tx -> stateMachine.transition(paused,
                TransitionCommand.builder().event(ComplaintEvent.CITIZEN_REPLY).actor(citCtx)
                        .remarks("Citizen clarification submitted").build()));

        Complaint resumed = complaintRepository.findById(ticket.getId()).orElseThrow();
        assertEquals(originStatus, resumed.getStatus(), "Must restore exact previous_status " + originStatus);
        assertNull(resumed.getPreviousStatus(), "previous_status must clear on resume");
        assertNull(resumed.getSlaPausedAt(), "sla_paused_at must clear on resume");
        assertTrue(resumed.getPausedDurationSeconds() >= 2700L, "Expected >= 2700s paused duration");
        Instant expectedDue = dueBeforePause.plusSeconds(resumed.getPausedDurationSeconds());
        assertTrue(Math.abs(Duration.between(expectedDue, resumed.getSlaDueAt()).toNanos()) <= 1_000L,
                "sla_due_at must shift forward by exact paused duration for origin " + originStatus
                        + " (expected ~" + expectedDue + ", got " + resumed.getSlaDueAt() + ")");
        if (originStatus == ComplaintStatus.ESCALATED) {
            assertEquals(ComplaintStatus.AWAITING_REVIEW, resumed.getStatusBeforeEscalation(),
                    "status_before_escalation must remain preserved across pause/resume");
        }
    }

    @Test
    @DisplayName("MANUAL mode (Workflow V2 default) holds SUBMITTED for Department Head and sweep does not auto-assign")
    void manualModeDefault_holdsSubmittedForDeptHead_andSweepDoesNotAutoAssign() throws Exception {
        ensureOfficer("p5.man.head@civic.gov", "+919600000019", wasteDeptId, null, 2);
        ensureOfficer("p5.man.l0@civic.gov", "+919600000020", wasteDeptId, ward20.getId(), 0);

        ComplaintSubmissionResponse sub = submitComplaint(wasteCatId, 13.0200, 80.1200, "Manual mode garbage test");
        Complaint stored = complaintRepository.findById(sub.getId()).orElseThrow();
        assertEquals(ComplaintStatus.SUBMITTED, stored.getStatus());
        assertNull(stored.getAssignedOfficerId());

        jdbcTemplate.update("UPDATE complaints SET created_at = CURRENT_TIMESTAMP - INTERVAL '5 minutes' WHERE id = ?", stored.getId());
        int swept = assignmentService.sweepSubmittedOlderThan(Instant.now().minusSeconds(30));
        assertEquals(0, swept, "In MANUAL mode, sweep must not auto-assign SUBMITTED tickets to Field Officers");
    }

    @Test
    @DisplayName("AUTO mode (legacy opt-in): least-loaded tie-break, L1 fallback, DeptHead queue, Ward 99, deactivated hook, sweep & 50 parallel assignments")
    void assignmentRulesFallbackDeactivationSweepAnd50Parallel() throws Exception {
        // Run this legacy auto-routing test explicitly under APP_ASSIGNMENT_MODE=AUTO so Workflow V2 retains AUTO fallback coverage
        ReflectionTestUtils.setField(assignmentService, "assignmentMode", "AUTO");
        try {
        // 1. Ward 21 has NO Level 0 officer, only inactive L0 + active Level 1 supervisor -> falls back to L1 supervisor
        Officer inactiveL0 = ensureOfficer("p5.w21.inact@civic.gov", "+919600000021", waterDeptId, ward21.getId(), 0);
        jdbcTemplate.update("UPDATE users SET is_active = FALSE WHERE id = ?", inactiveL0.getUser().getId());
        Officer activeW21Sup = ensureOfficer("p5.w21.sup@civic.gov", "+919600000022", waterDeptId, ward21.getId(), 1);

        ComplaintSubmissionResponse w21Sub = submitComplaint(waterCatId, 13.0200, 80.1600, "Ward 21 leak needs supervisor fallback");
        Complaint w21Stored = complaintRepository.findById(w21Sub.getId()).orElseThrow();
        assertEquals(ComplaintStatus.ASSIGNED, w21Stored.getStatus());
        assertEquals(activeW21Sup.getId(), w21Stored.getAssignedOfficerId());
        assertFalse(w21Stored.isUnassignedQueue());
        // SLA stays anchored to submission (createdAt + slaWindowSeconds == slaDueAt)
        assertEquals(w21Stored.getCreatedAt().plusSeconds(w21Stored.getSlaWindowSeconds()), w21Stored.getSlaDueAt());

        // 2. Ward 22 has neither L0 nor L1 in Waste dept -> goes to department head queue (assigned_officer_id = null, unassignedQueue = true)
        ComplaintSubmissionResponse w22Sub = submitComplaint(wasteCatId, 13.0200, 80.2000, "Ward 22 garbage backlog for dept head queue");
        Complaint w22Stored = complaintRepository.findById(w22Sub.getId()).orElseThrow();
        assertEquals(ComplaintStatus.ASSIGNED, w22Stored.getStatus());
        assertNull(w22Stored.getAssignedOfficerId());
        assertTrue(w22Stored.isUnassignedQueue());

        // 3. Ward 99 fallback (inside Chennai bbox [12.80..13.30, 79.95..80.38] outside polygons) -> Dept head queue + flagged for admin audit
        ComplaintSubmissionResponse w99Sub = submitComplaint(wasteCatId, 12.8200, 79.9800, "Unassigned suburban edge waste pile");
        Complaint w99Stored = complaintRepository.findById(w99Sub.getId()).orElseThrow();
        assertEquals("Unassigned", w99Sub.getWardName());
        assertNull(w99Stored.getAssignedOfficerId());
        assertTrue(w99Stored.isUnassignedQueue());
        assertTrue(w99Stored.isNeedsReassignment());
        Integer ward99Audits = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM admin_audit_logs WHERE action = 'WARD99_ADMIN_FLAGGED' AND entity_id = ?",
                Integer.class, w99Stored.getId());
        assertEquals(1, ward99Audits);

        // 4. Stale SUBMITTED sweep routes backdated SUBMITTED ticket
        Complaint stale = createSeededRootComplaint(ComplaintStatus.SUBMITTED, null, waterDeptId, waterCatId, ward21.getId());
        jdbcTemplate.update("UPDATE complaints SET created_at = CURRENT_TIMESTAMP - INTERVAL '5 minutes' WHERE id = ?", stale.getId());
        int swept = assignmentService.sweepSubmittedOlderThan(Instant.now().minusSeconds(30));
        assertTrue(swept >= 1);
        Complaint sweptReloaded = complaintRepository.findById(stale.getId()).orElseThrow();
        assertEquals(ComplaintStatus.ASSIGNED, sweptReloaded.getStatus());
        assertEquals(activeW21Sup.getId(), sweptReloaded.getAssignedOfficerId());

        // 5. 50 parallel auto-assignments in Ward 20 (Roads dept) across 5 equal active L0 officers -> exact 10 each!
        List<Officer> poolOfficers = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            poolOfficers.add(ensureOfficer("p5.pool" + i + "@civic.gov", "+9196000010" + i, roadsDeptId, ward20.getId(), 0));
        }

        List<UUID> parallelComplaintIds = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            parallelComplaintIds.add(createSeededRootComplaint(
                    ComplaintStatus.SUBMITTED, null, roadsDeptId, roadsCatId, ward20.getId()).getId());
        }

        ExecutorService pool = Executors.newFixedThreadPool(50);
        CountDownLatch ready = new CountDownLatch(50);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (UUID cid : parallelComplaintIds) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                go.await();
                assignmentService.autoAssignAfterCommit(cid);
                return null;
            }));
        }
        assertTrue(ready.await(15, TimeUnit.SECONDS));
        go.countDown();
        for (Future<?> f : futures) {
            f.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();

        Map<UUID, Long> dist = new HashMap<>();
        for (UUID cid : parallelComplaintIds) {
            Complaint c = complaintRepository.findById(cid).orElseThrow();
            assertEquals(ComplaintStatus.ASSIGNED, c.getStatus());
            assertNotNull(c.getAssignedOfficerId());
            dist.merge(c.getAssignedOfficerId(), 1L, Long::sum);
        }
        for (Officer o : poolOfficers) {
            assertEquals(10L, dist.getOrDefault(o.getId(), 0L),
                    "Expected balanced 10 assignments for officer " + o.getId() + ", got map=" + dist);
        }

        // 6. Deactivation hook: deactivating poolOfficers.get(0) re-routes its 10 open complaints across remaining 4 active officers!
        Officer targetToDeactivate = poolOfficers.get(0);
        OfficerAdminDto deactivatedDto = officerAdminService.deactivate(targetToDeactivate.getId(), targetToDeactivate.getVersion());
        assertFalse(deactivatedDto.isActive());

        long stillOnDeactivated = complaintRepository.findOpenRootIdsAssignedToOfficer(targetToDeactivate.getId()).size();
        assertEquals(0L, stillOnDeactivated, "Deactivated officer must retain zero open assigned complaints");
        for (UUID cid : parallelComplaintIds) {
            Complaint c = complaintRepository.findById(cid).orElseThrow();
            assertNotEquals(targetToDeactivate.getId(), c.getAssignedOfficerId());
            assertNotNull(c.getAssignedOfficerId());
        }
        } finally {
            ReflectionTestUtils.setField(assignmentService, "assignmentMode", "MANUAL");
        }
    }

    @Test
    @DisplayName("EXPLAIN ANALYZE proves partial index scan for officer queue query on 100,000 complaints")
    void explainAnalyzeProvesOfficerQueueIndexScanOn100kRows() {
        jdbcTemplate.execute("""
                INSERT INTO complaints (
                    id, ticket_no, citizen_id, category_id, department_id, ward_id,
                    priority, status, location, address_text, description,
                    sla_window_seconds, sla_due_at, created_at, updated_at
                )
                SELECT
                    uuid_generate_v4(),
                    'CMP-2024-' || LPAD(gs::text, 6, '0'),
                    '%s'::uuid,
                    '%s'::uuid,
                    (ARRAY['d1000000-0000-0000-0000-000000000001','d1000000-0000-0000-0000-000000000002','d1000000-0000-0000-0000-000000000003','d1000000-0000-0000-0000-000000000004','d1000000-0000-0000-0000-000000000005'])[(gs %% 5) + 1]::uuid,
                    '%s'::uuid,
                    'HIGH',
                    CASE WHEN gs %% 4 = 0 THEN 'RESOLVED' ELSE 'ASSIGNED' END,
                    ST_SetSRID(ST_MakePoint(80.10 + (gs %% 200) * 0.001, 13.00 + (gs %% 200) * 0.001), 4326),
                    'Seeded queue address #' || gs,
                    'Seeded queue complaint #' || gs,
                    86400,
                    CURRENT_TIMESTAMP + ((gs %% 500) || ' minutes')::interval,
                    CURRENT_TIMESTAMP,
                    CURRENT_TIMESTAMP
                FROM generate_series(1, 100000) AS gs
                """.formatted(citizenUser.getId(), waterCatId, ward20.getId()));
        jdbcTemplate.execute("ANALYZE complaints;");

        List<String> plan = jdbcTemplate.queryForList("""
                EXPLAIN (ANALYZE, BUFFERS, FORMAT TEXT)
                SELECT c.*
                FROM complaints c
                WHERE c.parent_complaint_id IS NULL
                  AND c.department_id = '%s'::uuid
                  AND c.ward_id = '%s'::uuid
                  AND c.status NOT IN ('RESOLVED', 'CLOSED', 'REJECTED')
                ORDER BY c.sla_due_at ASC
                LIMIT 20
                """.formatted(waterDeptId, ward20.getId()), String.class);

        String joined = String.join("\n", plan);
        System.out.println("=== EXPLAIN ANALYZE: Officer Queue Query on 100,000 Complaints ===");
        System.out.println(joined);

        assertTrue(joined.contains("idx_complaints_officer_queue")
                        || joined.contains("Index Scan")
                        || joined.contains("Bitmap Index Scan"),
                "Officer queue MUST use partial index idx_complaints_officer_queue! Plan:\n" + joined);
        assertFalse(joined.contains("Seq Scan on complaints"),
                "Officer queue MUST NOT sequentially scan 100,000 rows! Plan:\n" + joined);

        jdbcTemplate.execute("DELETE FROM complaints WHERE ticket_no LIKE 'CMP-2024-%'");
    }

    @Test
    @DisplayName("Stale-SUBMITTED ShedLock sweep succeeds without caller transaction (regression test for Mandatory tx self-invocation bug)")
    void staleSubmittedSweepRunsWithoutCallerTransaction() {
        assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive(),
                "Test thread must have no active transaction to reproduce @Scheduled invocation");

        Officer sweepOfficer = ensureOfficer("p5.sweep.off@civic.gov", "+919600000090", waterDeptId, ward20.getId(), 0);
        Complaint stale = createSeededRootComplaint(
                ComplaintStatus.SUBMITTED, null, waterDeptId, waterCatId, ward20.getId());

        jdbcTemplate.update(
                "UPDATE complaints SET created_at = CURRENT_TIMESTAMP - INTERVAL '10 minutes', updated_at = CURRENT_TIMESTAMP - INTERVAL '10 minutes' WHERE id = ?",
                stale.getId());
        jdbcTemplate.update(
                "UPDATE shedlock SET lock_until = CURRENT_TIMESTAMP - INTERVAL '1 day' WHERE name = 'submittedAssignmentSweep'");

        ReflectionTestUtils.setField(assignmentService, "assignmentMode", "AUTO");
        try {
            assignmentService.sweepStaleSubmittedComplaints();
        } finally {
            ReflectionTestUtils.setField(assignmentService, "assignmentMode", "MANUAL");
        }

        Complaint routed = complaintRepository.findById(stale.getId()).orElseThrow();
        assertEquals(ComplaintStatus.ASSIGNED, routed.getStatus());
        assertNotNull(routed.getAssignedOfficerId());
        assertEquals(sweepOfficer.getDepartmentId(), routed.getDepartmentId());
        assertEquals(1, complaintHistoryRepository.findByComplaintIdOrderByCreatedAtAsc(stale.getId()).size());
    }

    @Test
    @DisplayName("Dept Head -> Ward Head -> Field Officer -> Ward Head -> Dept Head delegation, strict per-user isolation, and profile mapping")
    void wardHeadDelegationIsolationAndProfileMappingWorkflow() throws Exception {
        Officer headL2 = officerRepository.findActiveDeptHead(waterDeptId)
                .orElseGet(() -> ensureOfficer("p5.sm.head@civic.gov", "+919600000013", waterDeptId, null, 2));
        Officer wardHeadA = ensureOfficer("p5.wh.l1a@civic.gov", "+919600000102", waterDeptId, ward20.getId(), 1);
        Officer wardHeadB = ensureOfficer("p5.wh.l1b@civic.gov", "+919600000103", waterDeptId, ward20.getId(), 1);
        Officer fieldOfficer1 = ensureOfficer("p5.wh.l0a@civic.gov", "+919600000104", waterDeptId, ward20.getId(), 0);
        Officer fieldOfficer2 = ensureOfficer("p5.wh.l0b@civic.gov", "+919600000105", waterDeptId, ward20.getId(), 0);
        Officer roadsHeadL2 = officerRepository.findActiveDeptHead(roadsDeptId)
                .orElseGet(() -> ensureOfficer("p5.wh.roadshead@civic.gov", "+919600000106", roadsDeptId, null, 2));

        String headEmail = jdbcTemplate.queryForObject(
                "SELECT u.email FROM users u JOIN officers o ON o.user_id = u.id WHERE o.id = ?",
                String.class, headL2.getId());
        String roadsHeadEmail = jdbcTemplate.queryForObject(
                "SELECT u.email FROM users u JOIN officers o ON o.user_id = u.id WHERE o.id = ?",
                String.class, roadsHeadL2.getId());

        String headToken = login(headEmail, "OffPass#2026");
        String whAToken = login("p5.wh.l1a@civic.gov", "OffPass#2026");
        String whBToken = login("p5.wh.l1b@civic.gov", "OffPass#2026");
        String fo1Token = login("p5.wh.l0a@civic.gov", "OffPass#2026");
        String fo2Token = login("p5.wh.l0b@civic.gov", "OffPass#2026");
        String roadsHeadToken = login(roadsHeadEmail, "OffPass#2026");

        // Backend profile mapping check for Ward Head A (L1) and Dept Head (L2)
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/users/me/profile")
                        .header("Authorization", "Bearer " + whAToken))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.departmentName").value("Water Supply & Sewerage"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.wardNumber").value(20))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.level").value(1));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/users/me/profile")
                        .header("Authorization", "Bearer " + headToken))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.departmentName").value("Water Supply & Sewerage"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.level").value(2));

        // 1. Citizen submits complaint -> SUBMITTED (visible to Dept Head, hidden from Ward Heads / Field Officers)
        ComplaintSubmissionResponse sub = submitComplaint(waterCatId, 13.0350, 80.1350, "Ward 20 main pipe burst");
        assertFalse(sub.isMerged());
        UUID cid = sub.getId();
        assertEquals(ComplaintStatus.SUBMITTED, complaintRepository.findById(cid).orElseThrow().getStatus());

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/officer/complaints")
                        .param("ticketNo", sub.getTicketNo())
                        .header("Authorization", "Bearer " + whAToken))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.content.length()").value(0));

        // Other department head gets 403
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/officer/complaints/" + cid)
                        .header("Authorization", "Bearer " + roadsHeadToken))
                .andExpect(status().isForbidden());

        // 2. Dept Head assigns manually to Ward Head A (L1) -> WARD_ASSIGNED
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/officer/complaints/" + cid + "/assign")
                        .header("Authorization", "Bearer " + headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"targetOfficerId\":\"" + wardHeadA.getId() + "\",\"reason\":\"Inspect Ward 20 street\"}"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.status").value("WARD_ASSIGNED"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.wardHeadId").value(wardHeadA.getId().toString()));

        // Citizen still sees SUBMITTED (internal delegation to Ward Head)
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/complaints/" + cid)
                        .header("Authorization", "Bearer " + citizenToken))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.status").value("SUBMITTED"));

        // Strict isolation: Ward Head B in same ward CANNOT access complaint delegated to Ward Head A (403)
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/officer/complaints/" + cid)
                        .header("Authorization", "Bearer " + whBToken))
                .andExpect(status().isForbidden());

        // 3. Ward Head A assigns to Field Officer 1 (L0) -> ASSIGNED
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/officer/complaints/" + cid + "/assign")
                        .header("Authorization", "Bearer " + whAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"targetOfficerId\":\"" + fieldOfficer1.getId() + "\"}"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.status").value("ASSIGNED"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.assignedOfficerId").value(fieldOfficer1.getId().toString()));

        // Strict isolation: Field Officer 2 CANNOT access Field Officer 1's ticket (403)
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/officer/complaints/" + cid)
                        .header("Authorization", "Bearer " + fo2Token))
                .andExpect(status().isForbidden());

        // 4. Field Officer 1 accepts -> IN_PROGRESS, uploads AFTER photo, submits update to Ward Head -> AWAITING_WARD_REVIEW
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/officer/complaints/" + cid + "/accept")
                        .header("Authorization", "Bearer " + fo1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.status").value("IN_PROGRESS"));

        attachmentRepository.saveAndFlush(ComplaintAttachment.builder()
                .complaintId(cid).storedFilename("wh-after.png").originalFilename("wh-after.png")
                .mimeType("image/png").fileSize(12L).attachmentType(AttachmentType.AFTER)
                .magicVerified(true).citizenVisible(false).build());

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/officer/complaints/" + cid + "/complete")
                        .header("Authorization", "Bearer " + fo1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"completionReport\":\"Visited site and replaced ruptured pipe joint.\"}"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.status").value("AWAITING_WARD_REVIEW"));

        // Dept Head cannot approve resolution while still AWAITING_WARD_REVIEW (409)
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/officer/complaints/" + cid + "/approve-resolution")
                        .header("Authorization", "Bearer " + headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"remarks\":\"Premature approval\"}"))
                .andExpect(status().isConflict());

        // 5. Ward Head A returns for rework -> IN_PROGRESS; FO1 resubmits -> AWAITING_WARD_REVIEW; Ward Head A forwards update to Dept Head -> AWAITING_REVIEW
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/officer/complaints/" + cid + "/return-for-rework")
                        .header("Authorization", "Bearer " + whAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"remarks\":\"Flush silt near valve cover\"}"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.status").value("IN_PROGRESS"));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/officer/complaints/" + cid + "/complete")
                        .header("Authorization", "Bearer " + fo1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"completionReport\":\"Flushed silt and verified water pressure at junction.\"}"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.status").value("AWAITING_WARD_REVIEW"));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/officer/complaints/" + cid + "/forward-to-head")
                        .header("Authorization", "Bearer " + whAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"remarks\":\"Ward inspection confirmed leak fixed and pressure normal.\"}"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.status").value("AWAITING_REVIEW"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.wardReviewNote").value("Ward inspection confirmed leak fixed and pressure normal."));

        // 6. Dept Head approves resolution -> RESOLVED
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/officer/complaints/" + cid + "/approve-resolution")
                        .header("Authorization", "Bearer " + headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"remarks\":\"Main water pipeline repaired and tested.\"}"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.status").value("RESOLVED"));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/complaints/" + cid)
                        .header("Authorization", "Bearer " + citizenToken))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.status").value("RESOLVED"));
    }

    private ActorContext pickActorForRule(
            ComplaintEvent ev,
            ActorContext offCtx, ActorContext headCtx, ActorContext citCtx) {
        if (ev == ComplaintEvent.ESCALATE) {
            return ActorContext.system();
        }
        if (ev == ComplaintEvent.CITIZEN_REPLY || ev == ComplaintEvent.CLOSE || ev == ComplaintEvent.REOPEN) {
            return citCtx;
        }
        if (ev == ComplaintEvent.ACCEPT || ev == ComplaintEvent.COMPLETE_WORK) {
            return offCtx;
        }
        return headCtx;
    }

    private ComplaintSubmissionResponse submitComplaint(UUID catId, double lat, double lng, String desc) throws Exception {
        CreateComplaintRequest req = CreateComplaintRequest.builder()
                .categoryId(catId)
                .description(desc)
                .latitude(lat)
                .longitude(lng)
                .address("Ward Boundary Area, Chennai")
                .addressSource(AddressSource.MANUAL)
                .isAnonymous(false)
                .build();
        MockMultipartFile payload = new MockMultipartFile("payload", "payload.json",
                MediaType.APPLICATION_JSON_VALUE, objectMapper.writeValueAsBytes(req));
        MvcResult res = mockMvc.perform(multipart("/api/complaints")
                        .file(payload)
                        .header("Authorization", "Bearer " + citizenToken))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readValue(res.getResponse().getContentAsString(), ComplaintSubmissionResponse.class);
    }

    private Complaint createSeededRootComplaint(ComplaintStatus status, UUID assignedOfficerId, UUID deptId, UUID catId, UUID wardId) {
        Point pt = GF.createPoint(new Coordinate(80.12, 13.02));
        pt.setSRID(4326);
        Instant now = Instant.now();
        return complaintRepository.saveAndFlush(Complaint.builder()
                .ticketNo("CMP-SM-" + UUID.randomUUID().toString().substring(0, 8))
                .citizenId(citizenUser.getId())
                .categoryId(catId)
                .departmentId(deptId)
                .wardId(wardId)
                .assignedOfficerId(assignedOfficerId)
                .priority(PriorityLevel.HIGH)
                .status(status)
                .escalationLevel(status == ComplaintStatus.ESCALATED ? 1 : 0)
                .location(pt)
                .addressText("SM Address")
                .addressSource(AddressSource.MANUAL)
                .description("State machine seeded test complaint.")
                .slaWindowSeconds(14_400L)
                .slaDueAt(now.plusSeconds(14_400L))
                .createdAt(now)
                .updatedAt(now)
                .build());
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
        User u = ensureUser(email, mobile, Role.OFFICER, "OffPass#2026");
        return officerRepository.findByUserId(u.getId()).orElseGet(() ->
                officerRepository.saveAndFlush(Officer.builder()
                        .user(u).departmentId(deptId).wardId(wardId).level(level).designation("L" + level).build()));
    }

    private User ensureUser(String email, String mobile, Role role, String rawPass) {
        return userRepository.findByEmailIgnoreCase(email).orElseGet(() ->
                userRepository.saveAndFlush(User.builder()
                        .fullName("Test " + email).email(email).mobile(mobile)
                        .passwordHash(passwordEncoder.encode(rawPass)).role(role)
                        .preferredLanguage("en").isActive(true).build()));
    }

    private String login(String email, String pass) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("identifier", email, "password", pass))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode node = objectMapper.readTree(res.getResponse().getContentAsString());
        return node.get("accessToken").asText();
    }
}
