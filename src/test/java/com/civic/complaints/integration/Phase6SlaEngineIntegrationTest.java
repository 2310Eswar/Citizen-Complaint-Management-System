package com.civic.complaints.integration;

import com.civic.complaints.dto.auth.LoginRequest;
import com.civic.complaints.dto.complaint.ComplaintSubmissionResponse;
import com.civic.complaints.dto.complaint.CreateComplaintRequest;
import com.civic.complaints.entity.*;
import com.civic.complaints.repository.*;
import com.civic.complaints.security.RateLimitService;
import com.civic.complaints.service.sla.SlaEngineService;
import com.civic.complaints.service.sla.SlaEngineService.TickResult;
import com.civic.complaints.service.sla.SlaSchedulerService;
import com.civic.complaints.service.workflow.ComplaintStateMachine;
import com.civic.complaints.service.workflow.ComplaintStateMachine.*;
import com.civic.complaints.service.workflow.WorkflowNotificationService;
import com.civic.complaints.support.MutableClock;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icegreen.greenmail.configuration.GreenMailConfiguration;
import com.icegreen.greenmail.junit5.GreenMailExtension;
import com.icegreen.greenmail.util.ServerSetupTest;
import jakarta.mail.internet.MimeMessage;
import net.javacrumbs.shedlock.core.DefaultLockingTaskExecutor;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import net.javacrumbs.shedlock.core.SimpleLock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.locationtech.jts.geom.*;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles({"dev", "test"})
@Testcontainers
class Phase6SlaEngineIntegrationTest {

    private static final GeometryFactory GF = new GeometryFactory(new PrecisionModel(), 4326);
    private static final Instant BASE_TIME = Instant.parse("2026-06-15T10:00:00Z");

    @TestConfiguration
    static class MutableClockConfig {
        @Bean
        @Primary
        public MutableClock mutableClock() {
            return MutableClock.utc(BASE_TIME);
        }
    }

    @Container
    static PostgreSQLContainer<?> postgis = new PostgreSQLContainer<>(
            DockerImageName.parse("postgis/postgis:16-3.4").asCompatibleSubstituteFor("postgres")
    );

    @RegisterExtension
    static GreenMailExtension greenMail = new GreenMailExtension(ServerSetupTest.SMTP.dynamicPort())
            .withConfiguration(GreenMailConfiguration.aConfig().withDisabledAuthentication())
            .withPerMethodLifecycle(false);

    @DynamicPropertySource
    static void configureProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgis::getJdbcUrl);
        registry.add("spring.datasource.username", postgis::getUsername);
        registry.add("spring.datasource.password", postgis::getPassword);
        registry.add("spring.mail.host", () -> "localhost");
        registry.add("spring.mail.port", () -> greenMail.getSmtp().getPort());
        registry.add("app.mail.retry-base-delay-ms", () -> 10);
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private TransactionTemplate transactionTemplate;
    @Autowired private MutableClock clock;
    @Autowired private SlaEngineService slaEngineService;
    @Autowired private ComplaintStateMachine stateMachine;
    @Autowired private LockProvider lockProvider;
    @Autowired private UserRepository userRepository;
    @Autowired private OfficerRepository officerRepository;
    @Autowired private DepartmentRepository departmentRepository;
    @Autowired private WardRepository wardRepository;
    @Autowired private ComplaintRepository complaintRepository;
    @Autowired private ComplaintAttachmentRepository attachmentRepository;
    @Autowired private ComplaintHistoryRepository historyRepository;
    @Autowired private EscalationRepository escalationRepository;
    @Autowired private AdminAuditLogRepository auditLogRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private RateLimitService rateLimitService;

    @MockitoSpyBean
    private WorkflowNotificationService notificationServiceSpy;

    private final UUID waterDeptId = UUID.fromString("d1000000-0000-0000-0000-000000000001");
    private final UUID waterCatId = UUID.fromString("c1000000-0000-0000-0000-000000000001"); // CRITICAL 4h/2h
    private final UUID roadsDeptId = UUID.fromString("d1000000-0000-0000-0000-000000000003");
    private final UUID healthDeptId = UUID.fromString("d1000000-0000-0000-0000-000000000005");
    private final UUID healthCatId = UUID.fromString("c1000000-0000-0000-0000-000000000003"); // fallback / garbage

    private Ward ward40;
    private Ward ward41;
    private User citizen;
    private Officer l0Officer;
    private Officer l1Supervisor;
    private Officer l2Head;
    private Officer l3Commissioner;

    @BeforeEach
    void setUp() throws Exception {
        clock.setInstant(BASE_TIME);
        rateLimitService.clearBucketsForTest();
        greenMail.purgeEmailFromAllMailboxes();
        Mockito.reset(notificationServiceSpy);

        // Close any leftover open complaints from earlier test methods so SLA ticks remain isolated
        jdbcTemplate.update("""
                UPDATE complaints
                SET status = 'CLOSED',
                    closed_at = COALESCE(closed_at, NOW()),
                    final_breach_at = COALESCE(final_breach_at, NOW()),
                    sla_paused_at = NULL
                WHERE status NOT IN ('RESOLVED', 'CLOSED', 'REJECTED')
                """);

        ward40 = ensureWard(40, "SLA Ward 40", 80.3000, 13.1000, 80.3400, 13.1400);
        ward41 = ensureWard(41, "SLA Ward 41", 80.3400, 13.1000, 80.3800, 13.1400);

        citizen = ensureUser("p6.citizen@demo.com", "+919700000001", Role.CITIZEN, "Phase6Cit#2026");
        l0Officer = ensureOfficer("p6.l0@civic.gov", "+919700000010", waterDeptId, ward40.getId(), 0, "Junior Engineer");
        l1Supervisor = ensureOfficer("p6.l1@civic.gov", "+919700000011", waterDeptId, ward40.getId(), 1, "AE Supervisor");
        l2Head = ensureOfficer("p6.l2@civic.gov", "+919700000012", waterDeptId, null, 2, "Water Dept Head");
        l3Commissioner = ensureOfficer("p6.l3@civic.gov", "+919700000013", waterDeptId, null, 3, "Commissioner");

        departmentRepository.findById(waterDeptId).ifPresent(dept -> {
            if (!Objects.equals(dept.getHeadOfficerId(), l2Head.getId())) {
                dept.setHeadOfficerId(l2Head.getId());
                departmentRepository.save(dept);
            }
        });
    }

    @Test
    @DisplayName("75%/90% warnings fire once to correct officers + Dept Head CC (never citizens), freeze on pause, shift on resume, and catch-up skips stale warnings")
    void thresholdWarningsFreezePauseResumeAndCatchUp() throws Exception {
        String citizenToken = login("p6.citizen@demo.com", "Phase6Cit#2026");
        ComplaintSubmissionResponse sub = submitComplaint(citizenToken, waterCatId, 13.1200, 80.3200, false);
        UUID complaintId = sub.getId();

        // In V2 MANUAL default mode, Dept Head assigns submitted complaint to l0Officer cleanly
        String l2InitToken = login("p6.l2@civic.gov", "Phase6Off#2026");
        mockMvc.perform(post("/api/officer/complaints/" + complaintId + "/assign")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + l2InitToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"targetOfficerId\":\"" + l0Officer.getId() + "\",\"reason\":\"Assign to Ward 40 Field Officer\"}"))
                .andExpect(status().isOk());

        // Drain initial submission + awaiting-assignment + assignment async emails before timing SLA warnings
        assertTrue(greenMail.waitForIncomingEmail(5000, 4));
        greenMail.purgeEmailFromAllMailboxes();

        // T+2h59m (fraction < 0.75) -> 0 warnings
        clock.advance(Duration.ofHours(2).plusMinutes(59));
        TickResult tickBefore = slaEngineService.runTick();
        assertEquals(0, tickBefore.warnings75Sent());
        assertEquals(0, tickBefore.warnings90Sent());
        assertEquals(0, greenMail.getReceivedMessages().length);

        // T+3h00m (exact 0.75 of 4h) -> 75% warning once to assigned handler AND copied to active Dept Head (never citizen)
        clock.advance(Duration.ofMinutes(1));
        TickResult tick75 = slaEngineService.runTick();
        assertEquals(1, tick75.warnings75Sent());
        assertTrue(greenMail.waitForIncomingEmail(5000, 2));
        List<String> recips75 = Arrays.stream(greenMail.getReceivedMessages())
                .map(m -> {
                    try { return m.getAllRecipients()[0].toString(); } catch (Exception e) { return ""; }
                }).toList();
        assertEquals(2, recips75.size());
        assertTrue(recips75.contains("p6.l0@civic.gov"));
        assertTrue(recips75.contains("p6.l2@civic.gov"));
        greenMail.purgeEmailFromAllMailboxes();

        // Repeat tick does not duplicate 75% warning
        assertEquals(0, slaEngineService.runTick().warnings75Sent());

        // Assigned Field Officer accepts -> IN_PROGRESS; Department Head (not L0) sends info request -> pause at T+3h05m. Advance +5h while paused -> zero warnings/escalations!
        clock.advance(Duration.ofMinutes(5));
        String l0Token = login("p6.l0@civic.gov", "Phase6Off#2026");
        String l2Token = login("p6.l2@civic.gov", "Phase6Off#2026");
        mockMvc.perform(post("/api/officer/complaints/" + complaintId + "/accept")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + l0Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"remarks\":\"Inspecting\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/officer/complaints/" + complaintId + "/send-info-request")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + l2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"Please provide street landmark\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.slaState").value("PAUSED"));
        assertTrue(greenMail.waitForIncomingEmail(5000, 1));
        greenMail.purgeEmailFromAllMailboxes();

        clock.advance(Duration.ofHours(5));
        TickResult pausedTick = slaEngineService.runTick();
        assertEquals(0, pausedTick.warnings75Sent());
        assertEquals(0, pausedTick.warnings90Sent());
        assertEquals(0, pausedTick.escalationsProcessed());

        // Citizen replies -> resumes SLA (+5h shifted due_at); remaining is still 55m
        greenMail.purgeEmailFromAllMailboxes();
        String freshCitToken = login("p6.citizen@demo.com", "Phase6Cit#2026");
        mockMvc.perform(post("/api/complaints/" + complaintId + "/comments")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + freshCitToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Near water tank corner\",\"visibility\":\"PUBLIC\"}"))
                .andExpect(status().isCreated());
        greenMail.purgeEmailFromAllMailboxes();

        // Advance 32m -> elapsed effective 3h37m / 4h00m (3.616/4.0 = 0.904 >= 0.90) -> 90% warning once to handler + L1 supervisor + L2 Dept Head
        clock.advance(Duration.ofMinutes(32));
        TickResult tick90 = slaEngineService.runTick();
        assertEquals(1, tick90.warnings90Sent());
        assertTrue(greenMail.waitForIncomingEmail(5000, 3));
        List<String> recips90 = Arrays.stream(greenMail.getReceivedMessages())
                .map(m -> {
                    try { return m.getAllRecipients()[0].toString(); } catch (Exception e) { return ""; }
                }).toList();
        assertTrue(recips90.contains("p6.l0@civic.gov"));
        assertTrue(recips90.contains("p6.l1@civic.gov"));
        assertTrue(recips90.contains("p6.l2@civic.gov"));
        assertFalse(recips90.contains("p6.citizen@demo.com"), "Citizens must NEVER receive SLA warning emails");
        greenMail.purgeEmailFromAllMailboxes();
    }

    @Test
    @DisplayName("V2 Escalation preserves assigned_officer_id, advances escalation_handler_id L1->L2->L3, unlocks L3 actions only at level 3, and flags final breach")
    void escalationChainPreservesAssignedOfficerAndL3FinalBreach() throws Exception {
        // Assign complaint explicitly (V2 MANUAL intake) to p6.l0
        Complaint direct = createDirectComplaint(waterDeptId, waterCatId, ward40.getId(),
                PriorityLevel.CRITICAL, BASE_TIME, BASE_TIME.plus(Duration.ofHours(4)), l0Officer.getId(), ComplaintStatus.IN_PROGRESS);
        UUID complaintId = direct.getId();
        attachAfterPhoto(complaintId);

        // Simulate 10-day outage: complaint is well past its 4h window and neither 75% nor 90% ran yet
        clock.advance(Duration.ofDays(10));

        // Tick 1: strictly escalates 0 -> 1, sets escalationHandlerId = l1Supervisor while PRESERVING assignedOfficerId = l0Officer!
        TickResult t1 = slaEngineService.runTick();
        assertEquals(0, t1.warnings75Sent());
        assertEquals(0, t1.warnings90Sent());
        assertEquals(1, t1.escalationsProcessed());

        Complaint after1 = complaintRepository.findById(complaintId).orElseThrow();
        assertEquals(ComplaintStatus.ESCALATED, after1.getStatus());
        assertEquals(1, after1.getEscalationLevel());
        assertEquals(l0Officer.getId(), after1.getAssignedOfficerId(), "Escalation must NEVER overwrite assigned_officer_id");
        assertEquals(l1Supervisor.getId(), after1.getEscalationHandlerId());
        assertNotNull(after1.getFirstBreachedAt());
        assertEquals(7200L, after1.getSlaWindowSeconds());

        // Assigned L0 Field Officer RETAINS queue visibility, detail access & work access (COMPLETE_WORK) across escalation
        String l0Token = login("p6.l0@civic.gov", "Phase6Off#2026");
        String l1Token = login("p6.l1@civic.gov", "Phase6Off#2026");
        String l3Token = login("p6.l3@civic.gov", "Phase6Off#2026");
        mockMvc.perform(get("/api/officer/complaints?status=ESCALATED")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + l0Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].id", hasItem(complaintId.toString())));

        MvcResult detailRes = mockMvc.perform(get("/api/officer/complaints/" + complaintId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + l0Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.slaState").value("ON_TRACK"))
                .andExpect(jsonPath("$.slaCycle").value(1))
                .andExpect(jsonPath("$.serverTime").isNotEmpty())
                .andReturn();
        String detailBody = detailRes.getResponse().getContentAsString();
        assertFalse(detailBody.contains("p6.citizen@demo.com"), "Unmasked citizen email must never leak");
        assertFalse(detailBody.contains("+919700000001"), "Unmasked citizen mobile must never leak");

        // Unrelated other L0 officer has NO read access (V2 removed legacy previous-handler rule and limits L0 strictly to assignedOfficerId == me)
        ensureOfficer("p6.l0.other@civic.gov", "+919700000099", waterDeptId, ward40.getId(), 0, "Other Engineer");
        String otherL0Token = login("p6.l0.other@civic.gov", "Phase6Off#2026");
        mockMvc.perform(get("/api/officer/complaints/" + complaintId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + otherL0Token))
                .andExpect(status().isForbidden());

        // L0 still CANNOT reject (403); L1 Supervisor CANNOT reject (403); L3 Commissioner (< 3) CANNOT act (403)
        mockMvc.perform(post("/api/officer/complaints/" + complaintId + "/reject")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + l0Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"remarks\":\"L0 cannot reject\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/officer/complaints/" + complaintId + "/reject")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + l1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"remarks\":\"L1 cannot reject\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/officer/complaints/" + complaintId + "/publish-update")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + l3Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"L3 cannot act below level 3\"}"))
                .andExpect(status().isForbidden());

        // Advance +2h1m -> Tick 2: ESCALATED -> ESCALATED (1 -> 2), escalationHandlerId = l2Head, assignedOfficerId still l0Officer
        clock.advance(Duration.ofHours(2).plusMinutes(1));
        assertEquals(1, slaEngineService.runTick().escalationsProcessed());
        Complaint after2 = complaintRepository.findById(complaintId).orElseThrow();
        assertEquals(2, after2.getEscalationLevel());
        assertEquals(l0Officer.getId(), after2.getAssignedOfficerId());
        assertEquals(l2Head.getId(), after2.getEscalationHandlerId());

        // Advance +2h1m -> Tick 3: ESCALATED -> ESCALATED (2 -> 3), escalationHandlerId = l3Commissioner, L3 now in escalatedToMe!
        clock.advance(Duration.ofHours(2).plusMinutes(1));
        assertEquals(1, slaEngineService.runTick().escalationsProcessed());
        Complaint after3 = complaintRepository.findById(complaintId).orElseThrow();
        assertEquals(3, after3.getEscalationLevel());
        assertEquals(l0Officer.getId(), after3.getAssignedOfficerId());
        assertEquals(l3Commissioner.getId(), after3.getEscalationHandlerId());

        // Re-authenticate after >4h test clock advancement (15m JWT lifetime expired l3Token)
        String freshL3Token = login("p6.l3@civic.gov", "Phase6Off#2026");
        mockMvc.perform(get("/api/officer/complaints?escalatedToMe=true")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + freshL3Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].id", hasItem(complaintId.toString())));

        // Verify escalation history rows (3 distinct levels in cycle 1)
        List<Escalation> escRows = escalationRepository.findByComplaintIdOrderByEscalatedAtAsc(complaintId);
        assertEquals(3, escRows.size());
        assertEquals(List.of(1, 2, 3), escRows.stream().map(Escalation::getToLevel).toList());
        assertEquals(l0Officer.getId(), escRows.get(0).getPreviousOfficerId());
        assertEquals(l1Supervisor.getId(), escRows.get(1).getPreviousOfficerId());
        assertEquals(l2Head.getId(), escRows.get(2).getPreviousOfficerId());

        // Advance +2h1m -> Tick 4: Level 3 FINAL BREACH (flags public report & sets final_breach_at once)
        clock.advance(Duration.ofHours(2).plusMinutes(1));
        TickResult finalTick = slaEngineService.runTick();
        assertEquals(0, finalTick.escalationsProcessed());
        assertEquals(1, finalTick.finalBreaches());

        Complaint afterFinal = complaintRepository.findById(complaintId).orElseThrow();
        assertEquals(3, afterFinal.getEscalationLevel());
        assertNotNull(afterFinal.getFinalBreachAt());
        assertTrue(afterFinal.isPublicSlaFlagged());
        assertTrue(auditLogRepository.findAll().stream()
                .anyMatch(a -> "SLA_FINAL_L3_BREACH".equals(a.getAction()) && complaintId.equals(a.getEntityId())));

        // Advance +2h1m -> Tick 5: stops escalating cleanly
        clock.advance(Duration.ofHours(2).plusMinutes(1));
        TickResult stopped = slaEngineService.runTick();
        assertEquals(0, stopped.batchChecked());
        assertEquals(0, stopped.finalBreaches());
    }

    @Test
    @DisplayName("Fallback writes ESCALATION_NO_HANDLER audit when no Commissioner/Head; MET vs BREACHED outcome & Reopen increments cycle and boosts priority")
    void fallbackAuditResolutionOutcomeAndReopen() throws Exception {
        // Test 1: No active Dept Head & no L1 in roadsDept -> ESCALATED to Commissioner (or NO_HANDLER audit when L3 absent too)
        Complaint orphaned = createDirectComplaint(roadsDeptId, UUID.fromString("c1000000-0000-0000-0000-000000000004"),
                ward41.getId(), PriorityLevel.LOW, BASE_TIME.minusSeconds(10), BASE_TIME.minusSeconds(5), l0Officer.getId(), ComplaintStatus.IN_PROGRESS);
        // Temporarily deactivate L3 so orphan truly exercises NO_HANDLER audit + needsReassignment
        jdbcTemplate.update("UPDATE users SET is_active = FALSE WHERE id = ?", l3Commissioner.getUser().getId());
        try {
            assertEquals(1, slaEngineService.runTick().escalationsProcessed());
        } finally {
            jdbcTemplate.update("UPDATE users SET is_active = TRUE WHERE id = ?", l3Commissioner.getUser().getId());
        }
        Complaint escalatedOrphan = complaintRepository.findById(orphaned.getId()).orElseThrow();
        assertTrue(escalatedOrphan.isNeedsReassignment());
        assertTrue(auditLogRepository.findAll().stream()
                .anyMatch(a -> "ESCALATION_NO_HANDLER".equals(a.getAction()) && orphaned.getId().equals(a.getEntityId())));

        // Test 2: On-time complaint completed by Field Officer then approved by Dept Head -> SLA outcome MET; Reopen -> LOW->MEDIUM, slaCycle=2
        Complaint onTime = createDirectComplaint(waterDeptId, waterCatId, ward40.getId(),
                PriorityLevel.LOW, BASE_TIME, BASE_TIME.plus(Duration.ofHours(24)), l0Officer.getId(), ComplaintStatus.AWAITING_REVIEW);
        jdbcTemplate.update("UPDATE complaints SET completion_report = 'Completed valve swap' WHERE id = ?", onTime.getId());
        attachAfterPhoto(onTime.getId());

        String headToken = login("p6.l2@civic.gov", "Phase6Off#2026");
        mockMvc.perform(post("/api/officer/complaints/" + onTime.getId() + "/approve-resolution")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"remarks\":\"Fixed well inside SLA\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.slaOutcome").value("MET"));

        // Resolved complaint does NOT trigger 75%/90% warnings even when clock passes deadline
        clock.advance(Duration.ofHours(30));
        assertEquals(0, slaEngineService.runTick().warnings75Sent());

        // Citizen reopens resolved complaint via state machine -> priority LOW -> MEDIUM, slaCycle 1 -> 2
        Complaint resolvedLoaded = complaintRepository.findById(onTime.getId()).orElseThrow();
        transactionTemplate.executeWithoutResult(st ->
                stateMachine.transition(resolvedLoaded, TransitionCommand.builder()
                        .event(ComplaintEvent.REOPEN)
                        .actor(ActorContext.builder().role(Role.CITIZEN).userId(citizen.getId()).build())
                        .remarks("Leak recurred after repair")
                        .build())
        );

        Complaint reopened = complaintRepository.findById(onTime.getId()).orElseThrow();
        assertEquals(ComplaintStatus.REOPENED, reopened.getStatus());
        assertEquals(PriorityLevel.MEDIUM, reopened.getPriority());
        assertEquals(2, reopened.getSlaCycle());
        assertEquals(0, reopened.getEscalationLevel());
        assertNull(reopened.getFirstBreachedAt());
        assertNull(reopened.getSlaOutcome());
        assertNull(reopened.getCompletionReport());
        assertNull(reopened.getEscalationHandlerId());
        assertNotNull(reopened.getReopenedAt());
        assertFalse(reopened.isWarning75Sent());
        assertFalse(reopened.isWarning90Sent());

        // Test 3: Level-3 escalated complaint approved by Commissioner -> SLA outcome BREACHED
        Complaint breached = complaintRepository.findById(escalatedOrphan.getId()).orElseThrow();
        jdbcTemplate.update("UPDATE complaints SET escalation_level = 3, completion_report = 'Escalated fix' WHERE id = ?", breached.getId());
        breached.setEscalationLevel(3);
        breached.setCompletionReport("Escalated fix");
        attachAfterPhoto(breached.getId());
        transactionTemplate.executeWithoutResult(st ->
                stateMachine.transition(breached, TransitionCommand.builder()
                        .event(ComplaintEvent.APPROVE_RESOLUTION)
                        .actor(ActorContext.builder()
                                .role(Role.OFFICER)
                                .userId(l3Commissioner.getUser().getId())
                                .officerId(l3Commissioner.getId())
                                .officerLevel(3)
                                .build())
                        .remarks("Resolved after breach")
                        .build())
        );
        assertEquals(SlaOutcome.BREACHED, complaintRepository.findById(breached.getId()).orElseThrow().getSlaOutcome());
    }

    @Test
    @DisplayName("Responsible-party escalation: SUBMITTED & AWAITING_REVIEW go straight L2->L3 (SLA runs in AWAITING_REVIEW); missing L1 skips to L2 recording skipped_levels='1'")
    void responsiblePartyEscalationAndSkippedL1Verification() {
        // 1. SUBMITTED overdue -> responsible party is L2 -> jumps directly to L3 Commissioner (skipped_levels='1,2')
        Complaint subDue = createDirectComplaint(waterDeptId, waterCatId, ward40.getId(),
                PriorityLevel.CRITICAL, BASE_TIME.minus(Duration.ofHours(5)), BASE_TIME.minus(Duration.ofMinutes(1)),
                null, ComplaintStatus.SUBMITTED);
        // 2. AWAITING_REVIEW overdue -> SLA stays active -> responsible party is L2 -> jumps directly to L3 Commissioner
        Complaint revDue = createDirectComplaint(waterDeptId, waterCatId, ward40.getId(),
                PriorityLevel.CRITICAL, BASE_TIME.minus(Duration.ofHours(5)), BASE_TIME.minus(Duration.ofMinutes(1)),
                l0Officer.getId(), ComplaintStatus.AWAITING_REVIEW);
        // 3. ASSIGNED in Ward 41 (NO L1 Section Supervisor in Ward 41!) -> skips optional L1 -> lands at L2 Dept Head with skipped_levels='1'
        Officer w41L0 = ensureOfficer("p6.w41.l0@civic.gov", "+919700000041", waterDeptId, ward41.getId(), 0, "W41 Field Officer");
        Complaint noL1WardDue = createDirectComplaint(waterDeptId, waterCatId, ward41.getId(),
                PriorityLevel.CRITICAL, BASE_TIME.minus(Duration.ofHours(5)), BASE_TIME.minus(Duration.ofMinutes(1)),
                w41L0.getId(), ComplaintStatus.ASSIGNED);

        TickResult res = slaEngineService.runTick();
        assertEquals(3L, res.escalationsProcessed());

        Complaint subAfter = complaintRepository.findById(subDue.getId()).orElseThrow();
        assertEquals(3, subAfter.getEscalationLevel());
        assertEquals(l3Commissioner.getId(), subAfter.getEscalationHandlerId());
        assertEquals("1,2", escalationRepository.findByComplaintIdOrderByEscalatedAtAsc(subDue.getId()).get(0).getSkippedLevels());

        Complaint revAfter = complaintRepository.findById(revDue.getId()).orElseThrow();
        assertEquals(ComplaintStatus.ESCALATED, revAfter.getStatus());
        assertEquals(3, revAfter.getEscalationLevel());
        assertEquals(l0Officer.getId(), revAfter.getAssignedOfficerId());
        assertEquals(l3Commissioner.getId(), revAfter.getEscalationHandlerId());

        Complaint skipAfter = complaintRepository.findById(noL1WardDue.getId()).orElseThrow();
        assertEquals(2, skipAfter.getEscalationLevel());
        assertEquals(w41L0.getId(), skipAfter.getAssignedOfficerId());
        assertEquals(l2Head.getId(), skipAfter.getEscalationHandlerId());
        assertEquals("1", escalationRepository.findByComplaintIdOrderByEscalatedAtAsc(noL1WardDue.getId()).get(0).getSkippedLevels());
    }

    @Test
    @DisplayName("Concurrent ticks WITHOUT ShedLock produce strictly one escalation; ShedLock LockProvider enforces mutual exclusion")
    void concurrentDefenseInDepthAndShedLock() throws Exception {
        Complaint target = createDirectComplaint(waterDeptId, waterCatId, ward40.getId(),
                PriorityLevel.HIGH, BASE_TIME.minus(Duration.ofHours(5)), BASE_TIME.minus(Duration.ofMinutes(1)), l0Officer.getId(), ComplaintStatus.ASSIGNED);

        int threads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<TickResult>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                go.await();
                return slaEngineService.runTick();
            }));
        }
        assertTrue(ready.await(10, TimeUnit.SECONDS));
        go.countDown();

        long totalEscalatedAcrossThreads = 0;
        for (Future<TickResult> f : futures) {
            totalEscalatedAcrossThreads += f.get(20, TimeUnit.SECONDS).escalationsProcessed();
        }
        pool.shutdown();

        assertEquals(1L, totalEscalatedAcrossThreads, "Concurrent runTick() calls must escalate complaint strictly once");
        List<Escalation> rows = escalationRepository.findByComplaintIdOrderByEscalatedAtAsc(target.getId());
        assertEquals(1, rows.size());
        assertEquals(1, complaintRepository.findById(target.getId()).orElseThrow().getEscalationLevel());

        // Verify ShedLock LockProvider mutual exclusion directly
        LockConfiguration lockCfg = new LockConfiguration(
                Instant.now(), "testSlaExclusivity", Duration.ofSeconds(30), Duration.ofSeconds(5));
        ExecutorService lockPool = Executors.newFixedThreadPool(2);
        CountDownLatch lockReady = new CountDownLatch(2);
        CountDownLatch lockGo = new CountDownLatch(1);
        List<Future<Boolean>> lockOutcomes = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            lockOutcomes.add(lockPool.submit(() -> {
                lockReady.countDown();
                lockGo.await();
                Optional<SimpleLock> lock = lockProvider.lock(lockCfg);
                return lock.isPresent();
            }));
        }
        assertTrue(lockReady.await(10, TimeUnit.SECONDS));
        lockGo.countDown();
        int acquiredCount = 0;
        for (Future<Boolean> fo : lockOutcomes) {
            if (Boolean.TRUE.equals(fo.get(10, TimeUnit.SECONDS))) acquiredCount++;
        }
        lockPool.shutdown();
        assertEquals(1, acquiredCount, "ShedLock LockProvider must grant lock to strictly one contender");

        // Part B: Two separate SlaSchedulerService instances competing via ShedLock LockingTaskExecutor on a fresh overdue ticket
        Complaint target2 = createDirectComplaint(waterDeptId, waterCatId, ward40.getId(),
                PriorityLevel.HIGH, BASE_TIME.minus(Duration.ofHours(5)), BASE_TIME.minus(Duration.ofMinutes(1)), l0Officer.getId(), ComplaintStatus.ASSIGNED);
        jdbcTemplate.update("DELETE FROM shedlock WHERE name = 'slaEngineTick'");

        SlaSchedulerService instanceA = new SlaSchedulerService(slaEngineService);
        SlaSchedulerService instanceB = new SlaSchedulerService(slaEngineService);
        LockingTaskExecutor executorA = new DefaultLockingTaskExecutor(lockProvider);
        LockingTaskExecutor executorB = new DefaultLockingTaskExecutor(lockProvider);
        LockConfiguration slaLockCfg = new LockConfiguration(
                Instant.now(), "slaEngineTick", Duration.ofMinutes(4), Duration.ofSeconds(10));

        ExecutorService twoSchedPool = Executors.newFixedThreadPool(2);
        CountDownLatch schedReady = new CountDownLatch(2);
        CountDownLatch schedGo = new CountDownLatch(1);
        Future<Boolean> runA = twoSchedPool.submit(() -> {
            schedReady.countDown();
            schedGo.await();
            try {
                return executorA.executeWithLock((LockingTaskExecutor.TaskWithResult<Boolean>) () -> {
                    instanceA.scheduledTick();
                    return true;
                }, slaLockCfg).wasExecuted();
            } catch (Throwable t) {
                throw new RuntimeException(t);
            }
        });
        Future<Boolean> runB = twoSchedPool.submit(() -> {
            schedReady.countDown();
            schedGo.await();
            try {
                return executorB.executeWithLock((LockingTaskExecutor.TaskWithResult<Boolean>) () -> {
                    instanceB.scheduledTick();
                    return true;
                }, slaLockCfg).wasExecuted();
            } catch (Throwable t) {
                throw new RuntimeException(t);
            }
        });
        assertTrue(schedReady.await(10, TimeUnit.SECONDS));
        schedGo.countDown();
        int executedSchedulers = (Boolean.TRUE.equals(runA.get(15, TimeUnit.SECONDS)) ? 1 : 0)
                + (Boolean.TRUE.equals(runB.get(15, TimeUnit.SECONDS)) ? 1 : 0);
        twoSchedPool.shutdown();

        assertEquals(1, executedSchedulers, "Strictly one SlaSchedulerService instance may run under ShedLock");
        assertEquals(1, escalationRepository.findByComplaintIdOrderByEscalatedAtAsc(target2.getId()).size());
        assertEquals(1, complaintRepository.findById(target2.getId()).orElseThrow().getEscalationLevel());
    }

    @Test
    @DisplayName("500 overdue complaints process across batched ticks with zero duplicates; 1 failed complaint rolls back completely with zero leaked emails")
    void batch500OverdueAndFailureIsolationRollback() throws Exception {
        List<UUID> seededIds = new ArrayList<>(500);
        Instant created = BASE_TIME.minus(Duration.ofHours(10));
        Instant overdueDue = BASE_TIME.minus(Duration.ofMinutes(5));
        Timestamp createdTs = Timestamp.from(created);
        Timestamp dueTs = Timestamp.from(overdueDue);

        String insertSql = """
                INSERT INTO complaints (
                    id, ticket_no, citizen_id, category_id, department_id, ward_id,
                    description, address_text, address_source, location,
                    priority, status, escalation_level, sla_window_seconds, sla_due_at,
                    assigned_officer_id, created_at, updated_at
                ) VALUES (
                    ?, ?, ?, ?, ?, ?,
                    'Batch SLA overdue test', 'Chennai Test', 'MANUAL',
                    ST_SetSRID(ST_MakePoint(80.32, 13.12), 4326),
                    'HIGH', 'ASSIGNED', 0, 14400, ?,
                    ?, ?, ?
                )
                """;
        List<Object[]> batchArgs = new ArrayList<>(500);
        for (int i = 0; i < 500; i++) {
            UUID id = UUID.randomUUID();
            seededIds.add(id);
            String ticket = String.format("CMP-2026-99%04d", i + 1);
            batchArgs.add(new Object[]{id, ticket, citizen.getId(), waterCatId, waterDeptId, ward40.getId(),
                    dueTs, l0Officer.getId(), createdTs, createdTs});
        }
        jdbcTemplate.batchUpdate(insertSql, batchArgs);

        long totalEscalations = 0;
        for (int tick = 0; tick < 10; tick++) {
            TickResult res = slaEngineService.runTick();
            totalEscalations += res.escalationsProcessed();
            assertEquals(0, res.failures());
        }
        assertEquals(500L, totalEscalations);

        Integer escalatedCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM complaints WHERE ticket_no LIKE 'CMP-2026-99%' AND escalation_level = 1 AND status = 'ESCALATED'",
                Integer.class);
        Integer escRowCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM escalations e JOIN complaints c ON c.id = e.complaint_id WHERE c.ticket_no LIKE 'CMP-2026-99%'",
                Integer.class);
        assertEquals(500, escalatedCount);
        assertEquals(500, escRowCount);

        // Close those 500, then test failing-complaint isolation + rollback
        jdbcTemplate.update("UPDATE complaints SET status = 'CLOSED', closed_at = NOW() WHERE ticket_no LIKE 'CMP-2026-99%'");
        greenMail.purgeEmailFromAllMailboxes();

        List<Complaint> five = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            five.add(createDirectComplaint(waterDeptId, waterCatId, ward40.getId(), PriorityLevel.CRITICAL,
                    BASE_TIME.minus(Duration.ofHours(5)), BASE_TIME.minus(Duration.ofMinutes(10)).plusSeconds(i), l0Officer.getId(), ComplaintStatus.ASSIGNED));
        }
        UUID failId = five.get(2).getId();
        String failTicket = five.get(2).getTicketNo();

        doAnswer(inv -> {
            Complaint arg = inv.getArgument(0);
            if (arg != null && failId.equals(arg.getId())) {
                throw new RuntimeException("Simulated escalation failure mid-tx");
            }
            return inv.callRealMethod();
        }).when(notificationServiceSpy).notifyEscalationCitizens(any(), anyInt(), any());

        try {
            TickResult isolatedTick = slaEngineService.runTick();
            assertEquals(4L, isolatedTick.escalationsProcessed());
            assertEquals(1L, isolatedTick.failures());
        } finally {
            Mockito.reset(notificationServiceSpy);
        }

        // Failed complaint rolled back completely: still Level 0, ASSIGNED, 0 escalations rows
        Complaint stillAt0 = complaintRepository.findById(failId).orElseThrow();
        assertEquals(0, stillAt0.getEscalationLevel());
        assertEquals(ComplaintStatus.ASSIGNED, stillAt0.getStatus());
        assertTrue(escalationRepository.findByComplaintIdOrderByEscalatedAtAsc(failId).isEmpty());

        // And zero emails sent referencing failed ticket (because tx rolled back BEFORE AFTER_COMMIT)
        boolean anyEmailForFailedTicket = Arrays.stream(greenMail.getReceivedMessages())
                .anyMatch(m -> {
                    try {
                        return m.getSubject() != null && m.getSubject().contains(failTicket);
                    } catch (Exception e) {
                        return false;
                    }
                });
        assertFalse(anyEmailForFailedTicket, "Rolled-back complaint must never emit notification emails");
    }

    @Test
    @DisplayName("Officer SLA summary (incl. stale AWAITING_INFO & serverTime), admin scheduler-status, dev run-now, and role matrix")
    void monitoringApisStaleAwaitingInfoAndDevRunNow() throws Exception {
        // Stale awaiting info: paused 8 days ago
        createDirectComplaint(waterDeptId, waterCatId, ward40.getId(), PriorityLevel.HIGH,
                BASE_TIME.minus(Duration.ofDays(9)), BASE_TIME.plus(Duration.ofDays(1)), l0Officer.getId(), ComplaintStatus.AWAITING_INFO,
                BASE_TIME.minus(Duration.ofDays(8)));

        // Healthy active on-track complaint + 1 overdue complaint
        createDirectComplaint(waterDeptId, waterCatId, ward40.getId(), PriorityLevel.HIGH,
                BASE_TIME.minus(Duration.ofHours(5)), BASE_TIME.minus(Duration.ofMinutes(30)), l0Officer.getId(), ComplaintStatus.ASSIGNED);

        String adminToken = loginAdminOrCreate();
        String l1Token = login("p6.l1@civic.gov", "Phase6Off#2026");
        String citToken = login("p6.citizen@demo.com", "Phase6Cit#2026");

        mockMvc.perform(get("/api/officer/sla-summary")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + l1Token))
                .andExpect(status().isOk())
                .andExpect(header().exists("Date"))
                .andExpect(jsonPath("$.totalOpen").value(2))
                .andExpect(jsonPath("$.staleAwaitingInfoCount").value(1))
                .andExpect(jsonPath("$.breachedCount").value(1))
                .andExpect(jsonPath("$.bySlaState.PAUSED").value(1))
                .andExpect(jsonPath("$.bySlaState.BREACHED").value(1))
                .andExpect(jsonPath("$.serverTime").isNotEmpty());

        mockMvc.perform(get("/api/admin/scheduler-status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + l1Token))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/admin/scheduler-status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.overdueCount").value(greaterThanOrEqualTo(1)))
                .andExpect(jsonPath("$.oldestOverdueAgeSeconds").value(greaterThanOrEqualTo(1800)));

        // Dev run-now works in dev,test for ADMIN and is forbidden for CITIZEN
        mockMvc.perform(post("/api/admin/dev/sla/run-now")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/admin/dev/sla/run-now")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.escalationsProcessed").value(greaterThanOrEqualTo(1)))
                .andExpect(jsonPath("$.serverTime").isNotEmpty());
    }

    @Test
    @DisplayName("EXPLAIN ANALYZE on 100,000 complaints proves idx_complaints_sla_active index scan")
    void explainAnalyze100kComplaintsUsesActiveSlaIndex() {
        String plan = transactionTemplate.execute(status -> {
            status.setRollbackOnly();
            jdbcTemplate.execute("""
                    INSERT INTO complaints (
                        id, ticket_no, citizen_id, category_id, department_id, ward_id,
                        description, address_text, address_source, location, priority, status, escalation_level,
                        sla_window_seconds, sla_due_at, sla_paused_at, created_at, updated_at
                    )
                    SELECT
                        uuid_generate_v4(),
                        'CMP-2026-EX' || LPAD(g::text, 6, '0'),
                        '%s'::uuid,
                        '%s'::uuid,
                        '%s'::uuid,
                        '%s'::uuid,
                        'Explain analyze load row',
                        'Chennai',
                        'MANUAL',
                        ST_SetSRID(ST_MakePoint(80.32, 13.12), 4326),
                        'MEDIUM',
                        CASE WHEN g <= 95000 THEN 'RESOLVED' ELSE 'ASSIGNED' END,
                        0,
                        14400,
                        CASE
                            WHEN g > 99950 THEN TIMESTAMPTZ '2026-06-15 09:30:00Z'
                            ELSE TIMESTAMPTZ '2026-06-20 10:00:00Z'
                        END,
                        NULL,
                        TIMESTAMPTZ '2026-06-15 08:00:00Z',
                        TIMESTAMPTZ '2026-06-15 08:00:00Z'
                    FROM generate_series(1, 100000) AS g
                    """.formatted(citizen.getId(), waterCatId, waterDeptId, ward40.getId()));

            jdbcTemplate.execute("ANALYZE complaints");

            List<String> lines = jdbcTemplate.query(
                    """
                    EXPLAIN (ANALYZE, BUFFERS)
                    SELECT c.id
                    FROM complaints c
                    WHERE c.status IN ('SUBMITTED', 'ASSIGNED', 'IN_PROGRESS', 'AWAITING_REVIEW', 'ESCALATED', 'REOPENED')
                      AND c.sla_paused_at IS NULL
                      AND c.sla_due_at <= TIMESTAMPTZ '2026-06-15 10:00:00Z'
                      AND c.parent_complaint_id IS NULL
                      AND c.final_breach_at IS NULL
                    ORDER BY c.sla_due_at ASC
                    LIMIT 50
                    """,
                    (rs, rowNum) -> rs.getString(1));
            return String.join("\n", lines);
        });

        assertNotNull(plan);
        System.out.println("=== PHASE 6 SLA EXPLAIN ANALYZE (100k ROWS) ===\n" + plan + "\n============================================");
        assertTrue(plan.contains("idx_complaints_sla_active"),
                "Expected idx_complaints_sla_active usage in query plan:\n" + plan);
        assertFalse(plan.contains("Seq Scan on complaints"),
                "Unexpected full sequential scan on 100k complaints table:\n" + plan);
    }

    @Test
    @DisplayName("Paused AWAITING_INFO complaint is never escalated by SLA scheduler even well past deadline")
    void pausedAwaitingInfoComplaintIsNeverEscalatedEvenWellPastDeadline() throws Exception {
        Complaint pausedTicket = createDirectComplaint(waterDeptId, waterCatId, ward40.getId(),
                PriorityLevel.CRITICAL, BASE_TIME, BASE_TIME.plus(Duration.ofHours(4)),
                l0Officer.getId(), ComplaintStatus.IN_PROGRESS);
        String l2Token = login("p6.l2@civic.gov", "Phase6Off#2026");
        mockMvc.perform(post("/api/officer/complaints/" + pausedTicket.getId() + "/send-info-request")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + l2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"Confirm gate landmark before escalation.\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AWAITING_INFO"));

        // Advance +30 days far past the original 4h SLA deadline while paused
        clock.advance(Duration.ofDays(30));
        TickResult r1 = slaEngineService.runTick();
        TickResult r2 = slaEngineService.runTick();
        assertEquals(0, r1.escalationsProcessed());
        assertEquals(0, r1.warnings75Sent() + r1.warnings90Sent());
        assertEquals(0, r2.escalationsProcessed());

        Complaint stillPaused = complaintRepository.findById(pausedTicket.getId()).orElseThrow();
        assertEquals(ComplaintStatus.AWAITING_INFO, stillPaused.getStatus());
        assertEquals(ComplaintStatus.IN_PROGRESS, stillPaused.getPreviousStatus());
        assertEquals(0, stillPaused.getEscalationLevel());
        assertTrue(escalationRepository.findByComplaintIdOrderByEscalatedAtAsc(pausedTicket.getId()).isEmpty());
    }

    @Test
    @DisplayName("status_before_escalation tracks working stage across repeated escalations and controls exits")
    void statusBeforeEscalationTracksStageAndControlsEscalationExits() throws Exception {
        // 1. Escalating IN_PROGRESS sets status_before_escalation=IN_PROGRESS & preserves it L1 -> L2 -> L3
        Complaint workTicket = createDirectComplaint(waterDeptId, waterCatId, ward40.getId(),
                PriorityLevel.CRITICAL, BASE_TIME, BASE_TIME.plus(Duration.ofHours(4)),
                l0Officer.getId(), ComplaintStatus.IN_PROGRESS);
        attachAfterPhoto(workTicket.getId());

        clock.advance(Duration.ofHours(5));
        assertEquals(1, slaEngineService.runTick().escalationsProcessed());
        Complaint afterL1 = complaintRepository.findById(workTicket.getId()).orElseThrow();
        assertEquals(ComplaintStatus.ESCALATED, afterL1.getStatus());
        assertEquals(ComplaintStatus.IN_PROGRESS, afterL1.getStatusBeforeEscalation());

        clock.advance(Duration.ofHours(3));
        assertEquals(1, slaEngineService.runTick().escalationsProcessed());
        Complaint afterL2 = complaintRepository.findById(workTicket.getId()).orElseThrow();
        assertEquals(2, afterL2.getEscalationLevel());
        assertEquals(ComplaintStatus.IN_PROGRESS, afterL2.getStatusBeforeEscalation(),
                "status_before_escalation must remain preserved across repeated escalations");

        // Handling escalation via REASSIGN returns to ASSIGNED and clears status_before_escalation
        Officer altL0 = ensureOfficer("p6.l0.alt@civic.gov", "+919700000095", waterDeptId, ward40.getId(), 0, "Alt L0");
        String freshL2Token = login("p6.l2@civic.gov", "Phase6Off#2026");
        mockMvc.perform(post("/api/officer/complaints/" + workTicket.getId() + "/reassign")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + freshL2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"targetOfficerId\":\"" + altL0.getId() + "\",\"remarks\":\"Reassign escalated ticket\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ASSIGNED"));
        Complaint afterReassign = complaintRepository.findById(workTicket.getId()).orElseThrow();
        assertNull(afterReassign.getStatusBeforeEscalation());
        // Push workTicket's SLA forward so section 2 isolates reviewTicket's escalation runTick()
        afterReassign.setSlaDueAt(clock.instant().plus(Duration.ofHours(10)));
        complaintRepository.saveAndFlush(afterReassign);

        // 2. Escalating AWAITING_REVIEW -> L3 preserves AWAITING_REVIEW; blocks COMPLETE_WORK & ACCEPT (409); allows RETURN_FOR_REWORK -> IN_PROGRESS
        Complaint reviewTicket = createDirectComplaint(waterDeptId, waterCatId, ward40.getId(),
                PriorityLevel.CRITICAL, clock.instant(), clock.instant().plus(Duration.ofHours(4)),
                l0Officer.getId(), ComplaintStatus.AWAITING_REVIEW);
        reviewTicket.setCompletionReport("Completed work pending L2 review");
        complaintRepository.saveAndFlush(reviewTicket);
        attachAfterPhoto(reviewTicket.getId());

        clock.advance(Duration.ofHours(5));
        assertEquals(1, slaEngineService.runTick().escalationsProcessed());
        Complaint escReview = complaintRepository.findById(reviewTicket.getId()).orElseThrow();
        assertEquals(ComplaintStatus.ESCALATED, escReview.getStatus());
        assertEquals(3, escReview.getEscalationLevel());
        assertEquals(ComplaintStatus.AWAITING_REVIEW, escReview.getStatusBeforeEscalation());

        String freshL0Token = login("p6.l0@civic.gov", "Phase6Off#2026");
        mockMvc.perform(post("/api/officer/complaints/" + reviewTicket.getId() + "/complete")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + freshL0Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"completionReport\":\"Cannot complete twice\"}"))
                .andExpect(status().isConflict());
        mockMvc.perform(post("/api/officer/complaints/" + reviewTicket.getId() + "/accept")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + freshL0Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"remarks\":\"Cannot accept already completed ticket\"}"))
                .andExpect(status().isConflict());

        String latestL2Token = login("p6.l2@civic.gov", "Phase6Off#2026");
        mockMvc.perform(post("/api/officer/complaints/" + reviewTicket.getId() + "/return-for-rework")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + latestL2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"remarks\":\"Photo angle unclear; recapture joint\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"));
        assertNull(complaintRepository.findById(reviewTicket.getId()).orElseThrow().getStatusBeforeEscalation());
    }

    // ---- helpers ----

    private Ward ensureWard(int num, String name, double minLng, double minLat, double maxLng, double maxLat) {
        return wardRepository.findByWardNumber(num).orElseGet(() -> {
            org.locationtech.jts.geom.Polygon poly = GF.createPolygon(new Coordinate[]{
                    new Coordinate(minLng, minLat),
                    new Coordinate(maxLng, minLat),
                    new Coordinate(maxLng, maxLat),
                    new Coordinate(minLng, maxLat),
                    new Coordinate(minLng, minLat)
            });
            MultiPolygon mp = GF.createMultiPolygon(new org.locationtech.jts.geom.Polygon[]{poly});
            mp.setSRID(4326);
            return wardRepository.save(Ward.builder()
                    .wardNumber(num)
                    .name(name)
                    .boundary(mp)
                    .isActive(true)
                    .build());
        });
    }

    private User ensureUser(String email, String mobile, Role role, String rawPass) {
        return userRepository.findByEmailIgnoreCase(email).orElseGet(() ->
                userRepository.save(User.builder()
                        .fullName(email)
                        .email(email)
                        .mobile(mobile)
                        .passwordHash(passwordEncoder.encode(rawPass))
                        .role(role)
                        .isActive(true)
                        .preferredLanguage("en")
                        .build()));
    }

    private Officer ensureOfficer(String email, String mobile, UUID deptId, UUID wardId, int level, String designation) {
        User u = ensureUser(email, mobile, Role.OFFICER, "Phase6Off#2026");
        return officerRepository.findByUserId(u.getId()).orElseGet(() ->
                officerRepository.save(Officer.builder()
                        .user(u)
                        .departmentId(deptId)
                        .wardId(wardId)
                        .level(level)
                        .designation(designation)
                        .build()));
    }

    private String loginAdminOrCreate() throws Exception {
        return login("admin@civic.gov", "DemoPass@2026");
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
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("accessToken").asText();
    }

    private ComplaintSubmissionResponse submitComplaint(String token, UUID categoryId, double lat, double lng, boolean anonymous) throws Exception {
        CreateComplaintRequest req = CreateComplaintRequest.builder()
                .categoryId(categoryId)
                .description("Severe water main breakage near Ward 40 main junction")
                .latitude(lat)
                .longitude(lng)
                .accuracyMeters(10.0)
                .address("Ward 40 Main Rd")
                .addressSource(AddressSource.MANUAL)
                .isAnonymous(anonymous)
                .build();

        MockMultipartFile jsonPart = new MockMultipartFile(
                "payload", "", MediaType.APPLICATION_JSON_VALUE, objectMapper.writeValueAsBytes(req));
        MockMultipartFile imagePart = new MockMultipartFile(
                "files", "before.png", MediaType.IMAGE_PNG_VALUE, tinyPngBytes());

        MvcResult res = mockMvc.perform(multipart("/api/complaints")
                        .file(jsonPart)
                        .file(imagePart)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString()))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readValue(res.getResponse().getContentAsString(), ComplaintSubmissionResponse.class);
    }

    private Complaint createDirectComplaint(UUID deptId, UUID catId, UUID wardId, PriorityLevel priority,
                                            Instant createdAt, Instant dueAt, UUID assignedOfficerId, ComplaintStatus status) {
        return createDirectComplaint(deptId, catId, wardId, priority, createdAt, dueAt, assignedOfficerId, status, null);
    }

    private Complaint createDirectComplaint(UUID deptId, UUID catId, UUID wardId, PriorityLevel priority,
                                            Instant createdAt, Instant dueAt, UUID assignedOfficerId,
                                            ComplaintStatus status, Instant pausedAt) {
        org.locationtech.jts.geom.Point pt = GF.createPoint(new Coordinate(80.32, 13.12));
        pt.setSRID(4326);
        long win = Math.max(1L, Duration.between(createdAt, dueAt).getSeconds());
        return complaintRepository.save(Complaint.builder()
                .ticketNo("CMP-2026-" + (700000 + ThreadLocalRandom.current().nextInt(99999)))
                .citizenId(citizen.getId())
                .categoryId(catId)
                .departmentId(deptId)
                .wardId(wardId)
                .description("Direct SLA test complaint")
                .addressText("Chennai")
                .addressSource(AddressSource.MANUAL)
                .location(pt)
                .priority(priority)
                .status(status)
                .escalationLevel(0)
                .slaWindowSeconds(win)
                .slaDueAt(dueAt)
                .slaPausedAt(pausedAt)
                .assignedOfficerId(assignedOfficerId)
                .assignedAt(assignedOfficerId != null ? createdAt : null)
                .unassignedQueue(assignedOfficerId == null)
                .slaCycle(1)
                .createdAt(createdAt)
                .updatedAt(createdAt)
                .build());
    }

    private void attachAfterPhoto(UUID complaintId) {
        attachmentRepository.save(ComplaintAttachment.builder()
                .complaintId(complaintId)
                .storedFilename("test-after-" + complaintId + ".png")
                .thumbnailFilename("test-after-thumb-" + complaintId + ".webp")
                .originalFilename("after.png")
                .mimeType("image/png")
                .fileSize(128L)
                .width(10)
                .height(10)
                .sha256("a".repeat(64))
                .attachmentType(AttachmentType.AFTER)
                .magicVerified(true)
                .uploadedAt(clock.instant())
                .build());
    }

    private byte[] tinyPngBytes() throws Exception {
        BufferedImage img = new BufferedImage(12, 12, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.BLUE);
        g.fillRect(0, 0, 12, 12);
        g.dispose();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        return baos.toByteArray();
    }
}
