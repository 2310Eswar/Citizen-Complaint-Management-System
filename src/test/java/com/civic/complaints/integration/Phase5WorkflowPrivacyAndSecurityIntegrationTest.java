package com.civic.complaints.integration;

import com.civic.complaints.dto.complaint.CommentDtos.CreateCommentRequest;
import com.civic.complaints.dto.complaint.ComplaintDetailDto;
import com.civic.complaints.dto.complaint.ComplaintSubmissionResponse;
import com.civic.complaints.dto.complaint.CreateComplaintRequest;
import com.civic.complaints.dto.officer.OfficerWorkflowDtos.*;
import com.civic.complaints.entity.*;
import com.civic.complaints.repository.*;
import com.civic.complaints.security.RateLimitService;
import com.civic.complaints.service.workflow.ComplaintStateMachine;
import com.civic.complaints.service.workflow.ComplaintStateMachine.ActorContext;
import com.civic.complaints.service.workflow.ComplaintStateMachine.ComplaintEvent;
import com.civic.complaints.service.workflow.ComplaintStateMachine.TransitionCommand;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icegreen.greenmail.configuration.GreenMailConfiguration;
import com.icegreen.greenmail.junit5.GreenMailExtension;
import com.icegreen.greenmail.util.ServerSetupTest;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.locationtech.jts.geom.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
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

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
class Phase5WorkflowPrivacyAndSecurityIntegrationTest {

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
    @Autowired private UserRepository userRepository;
    @Autowired private OfficerRepository officerRepository;
    @Autowired private WardRepository wardRepository;
    @Autowired private ComplaintRepository complaintRepository;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private RateLimitService rateLimitService;
    @Autowired private AdminAuditLogRepository adminAuditLogRepository;
    @Autowired private ComplaintStateMachine stateMachine;
    @Autowired private TransactionTemplate transactionTemplate;

    private final UUID waterDeptId = UUID.fromString("d1000000-0000-0000-0000-000000000001");
    private final UUID waterCatId = UUID.fromString("c1000000-0000-0000-0000-000000000001");
    private final UUID roadsDeptId = UUID.fromString("d1000000-0000-0000-0000-000000000003");

    private static final String CIT_EMAIL = "priya.privacy@gmail.com";
    private static final String CIT_MOBILE = "+919876543210";
    private static final String CIT_NAME = "Priya Sundaram";

    private Ward ward30;
    private Ward ward31;
    private String citizenToken;
    private String linkedCitizenToken;
    private String l0WaterToken;
    private Officer l0WaterB;
    private String l0WaterBToken;
    private String l1WaterSupToken;
    private String l2WaterHeadToken;
    private String l3CommissionerToken;
    private String roadsL1Token;
    private String adminToken;

    @BeforeEach
    void setUp() throws Exception {
        rateLimitService.clearBucketsForTest();
        greenMail.purgeEmailFromAllMailboxes();

        ward30 = ensureWard(30, "Workflow Test Ward 30", 80.2000, 13.1000, 80.2400, 13.1400);
        ward31 = ensureWard(31, "Workflow Other Ward 31", 80.2400, 13.1000, 80.2800, 13.1400);

        ensureUser(CIT_NAME, CIT_EMAIL, CIT_MOBILE, Role.CITIZEN, "en");
        citizenToken = login(CIT_EMAIL, "WfPass#2026");

        ensureUser("Karthik Linked", "karthik.linked@gmail.com", "+919811112222", Role.CITIZEN, "ta");
        linkedCitizenToken = login("karthik.linked@gmail.com", "WfPass#2026");

        ensureOfficer("wf.w30.l0a@civic.gov", "+919800010001", waterDeptId, ward30.getId(), 0);
        l0WaterToken = login("wf.w30.l0a@civic.gov", "WfPass#2026");

        l0WaterB = ensureOfficer("wf.w30.l0b@civic.gov", "+919800010002", waterDeptId, ward30.getId(), 0);
        l0WaterBToken = login("wf.w30.l0b@civic.gov", "WfPass#2026");

        ensureOfficer("wf.w30.l1@civic.gov", "+919800010003", waterDeptId, ward30.getId(), 1);
        l1WaterSupToken = login("wf.w30.l1@civic.gov", "WfPass#2026");

        ensureOfficer("wf.water.l2@civic.gov", "+919800010004", waterDeptId, null, 2);
        l2WaterHeadToken = login("wf.water.l2@civic.gov", "WfPass#2026");

        ensureOfficer("wf.comm.l3@civic.gov", "+919800010005", waterDeptId, null, 3);
        l3CommissionerToken = login("wf.comm.l3@civic.gov", "WfPass#2026");

        ensureOfficer("wf.roads.l1@civic.gov", "+919800010006", roadsDeptId, ward30.getId(), 1);
        roadsL1Token = login("wf.roads.l1@civic.gov", "WfPass#2026");

        adminToken = login("admin@civic.gov", "DemoPass@2026");
    }

    @Test
    @DisplayName("Workflow V2 end-to-end: manual Dept Head assign, 422 MISSING_AFTER_PHOTO/REPORT, AWAITING_REVIEW hidden from citizen, rework, citizen 404, privacy & notifications")
    void fullWorkflowPrivacyAccessConcurrencyAndNotifications() throws Exception {
        // Updated for Workflow V2:
        // - Default MANUAL mode keeps submitted root complaint in SUBMITTED until Department Head calls /assign.
        // - Cross-citizen reads/attachments/comments return 404 (not 403).
        // - Field Officer L0 gets 403 on /resolve, /approve-resolution, /send-info-request, /reject, and PUBLIC comments;
        //   instead calls /flag-needs-info, /upload AFTER photo, and /complete -> AWAITING_REVIEW (hidden from citizen).
        // - Department Head approves resolution (setting AFTER photo citizenVisible=true) or returns for rework.

        // 1. Citizen submits root complaint -> stays SUBMITTED awaiting Dept Head; Linked citizen merges 15m away
        ComplaintSubmissionResponse root = submitComplaint(citizenToken, 13.1200, 80.2200,
                "Burst water supply pipe flooding intersection.", false);
        Complaint rootEntity = complaintRepository.findById(root.getId()).orElseThrow();
        assertEquals(ComplaintStatus.SUBMITTED, rootEntity.getStatus());
        assertNull(rootEntity.getAssignedOfficerId());

        // Add unrelated citizen to verify strict 404 anti-enumeration on /complaints/{id}, /attachments, /comments
        ensureUser("Other Stranger", "stranger@gmail.com", "+919822223333", Role.CITIZEN, "en");
        String strangerToken = login("stranger@gmail.com", "WfPass#2026");

        ComplaintSubmissionResponse child = submitComplaint(linkedCitizenToken, 13.1201, 80.2200,
                "Also affecting nearby houses.", false);
        assertTrue(child.isMerged());

        // Cross-citizen probes strictly return 404, not 403
        mockMvc.perform(get("/api/complaints/" + root.getId())
                        .header("Authorization", "Bearer " + strangerToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/complaints/" + root.getId() + "/comments")
                        .header("Authorization", "Bearer " + strangerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Snooping comment\",\"visibility\":\"PUBLIC\"}"))
                .andExpect(status().isNotFound());

        // Department Head assigns root complaint to l0WaterA via /assign
        Officer l0WaterA = officerRepository.findByUserId(
                userRepository.findByEmailIgnoreCase("wf.w30.l0a@civic.gov").orElseThrow().getId()).orElseThrow();
        mockMvc.perform(post("/api/officer/complaints/" + root.getId() + "/assign")
                        .header("Authorization", "Bearer " + l2WaterHeadToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(AssignComplaintRequest.builder()
                                .targetOfficerId(l0WaterA.getId())
                                .reason("Assigning Ward 30 primary technician")
                                .build())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("ASSIGNED")))
                .andExpect(jsonPath("$.assignedOfficerId", is(l0WaterA.getId().toString())));

        // Verify assigning to cross-department officer returns 422 Unprocessable Entity
        Officer roadsOff = ensureOfficer("wf.roads.l0@civic.gov", "+919800010099", roadsDeptId, ward30.getId(), 0);
        ComplaintSubmissionResponse diffDeptTest = submitComplaint(citizenToken, 13.1250, 80.2250,
                "Cross department guard check.", false);
        mockMvc.perform(post("/api/officer/complaints/" + diffDeptTest.getId() + "/assign")
                        .header("Authorization", "Bearer " + l2WaterHeadToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(AssignComplaintRequest.builder()
                                .targetOfficerId(roadsOff.getId())
                                .reason("Invalid cross dept attempt")
                                .build())))
                .andExpect(status().isUnprocessableEntity());

        UUID assignedOfficerId = l0WaterA.getId();
        String handlerToken = l0WaterToken;
        String nonHandlerL0Token = l0WaterBToken;
        Officer nonHandlerL0Officer = l0WaterB;

        // Child never appears in officer queue; acting on child directly returns 409
        mockMvc.perform(get("/api/officer/complaints")
                        .param("ticketNo", child.getTicketNo())
                        .header("Authorization", "Bearer " + l1WaterSupToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(0)));

        mockMvc.perform(post("/api/officer/complaints/" + child.getId() + "/accept")
                        .header("Authorization", "Bearer " + l1WaterSupToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isConflict());

        // Cross-dept and wrong L0 handler get 403
        mockMvc.perform(get("/api/officer/complaints/" + root.getId())
                        .header("Authorization", "Bearer " + roadsL1Token))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/officer/complaints/" + root.getId())
                        .header("Authorization", "Bearer " + nonHandlerL0Token))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/officer/complaints")
                        .header("Authorization", "Bearer " + citizenToken))
                .andExpect(status().isForbidden());

        // Assigned Level 0 and L2 Dept Head see W30 Water root complaint
        mockMvc.perform(get("/api/officer/complaints/" + root.getId())
                        .header("Authorization", "Bearer " + handlerToken))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/officer/complaints/" + root.getId())
                        .header("Authorization", "Bearer " + l2WaterHeadToken))
                .andExpect(status().isOk());

        // Un-escalated L3 Commissioner is read-only (403 on mutations below escalationLevel == 3)
        mockMvc.perform(post("/api/officer/complaints/" + root.getId() + "/publish-update")
                        .header("Authorization", "Bearer " + l3CommissionerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"Unescalated commissioner attempt\"}"))
                .andExpect(status().isForbidden());

        // 2. Concurrent accept race: two requests simultaneously -> one gets 200 OK, other gets 409 Conflict!
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        Callable<Integer> acceptCall = () -> {
            ready.countDown();
            go.await();
            MvcResult r = mockMvc.perform(post("/api/officer/complaints/" + root.getId() + "/accept")
                            .header("Authorization", "Bearer " + handlerToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"remarks\":\"Concurrent accept\"}"))
                    .andReturn();
            return r.getResponse().getStatus();
        };
        Future<Integer> f1 = pool.submit(acceptCall);
        Future<Integer> f2 = pool.submit(acceptCall);
        assertTrue(ready.await(10, TimeUnit.SECONDS));
        go.countDown();
        List<Integer> raceStatuses = List.of(f1.get(15, TimeUnit.SECONDS), f2.get(15, TimeUnit.SECONDS));
        pool.shutdown();
        assertTrue(raceStatuses.contains(200) && raceStatuses.contains(409),
                "Concurrent accept race MUST return one 200 and one 409, got: " + raceStatuses);

        // 3. Section Supervisor (L1) can reassign within own ward, blocked from cross-ward or PUBLIC comments
        Officer w31Off = ensureOfficer("wf.w31.l0@civic.gov", "+919800010077", waterDeptId, ward31.getId(), 0);
        mockMvc.perform(post("/api/officer/complaints/" + root.getId() + "/reassign")
                        .header("Authorization", "Bearer " + l1WaterSupToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(ReassignComplaintRequest.builder()
                                .targetOfficerId(w31Off.getId())
                                .remarks("L1 cross-ward blocked")
                                .build())))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/officer/complaints/" + root.getId() + "/reassign")
                        .header("Authorization", "Bearer " + l1WaterSupToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(ReassignComplaintRequest.builder()
                                .targetOfficerId(nonHandlerL0Officer.getId())
                                .remarks("Balancing ward shift workload")
                                .build())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("ASSIGNED")))
                .andExpect(jsonPath("$.assignedOfficerId", is(nonHandlerL0Officer.getId().toString())));

        // Accept by new Field Officer
        mockMvc.perform(post("/api/officer/complaints/" + root.getId() + "/accept")
                        .header("Authorization", "Bearer " + nonHandlerL0Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"remarks\":\"New handler accepted\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("IN_PROGRESS")));

        // 4. Field Officer CANNOT send-info-request or post PUBLIC comments (403); uses FLAG_NEEDS_INFO + INTERNAL note instead
        mockMvc.perform(post("/api/officer/complaints/" + root.getId() + "/send-info-request")
                        .header("Authorization", "Bearer " + nonHandlerL0Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"Field officer attempt\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/complaints/" + root.getId() + "/comments")
                        .header("Authorization", "Bearer " + nonHandlerL0Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(CreateCommentRequest.builder()
                                .body("Public comment blocked for L0")
                                .visibility(CommentVisibility.PUBLIC)
                                .build())))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/officer/complaints/" + root.getId() + "/flag-needs-info")
                        .header("Authorization", "Bearer " + nonHandlerL0Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"Need gate landmark from citizen\"}"))
                .andExpect(status().isOk());

        // Department Head sends info request -> AWAITING_INFO (saves previous_status=IN_PROGRESS & pauses SLA)
        mockMvc.perform(post("/api/officer/complaints/" + root.getId() + "/send-info-request")
                        .header("Authorization", "Bearer " + l2WaterHeadToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"Share gate landmark for excavation.\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("AWAITING_INFO")))
                .andExpect(jsonPath("$.previousStatus", is("IN_PROGRESS")))
                .andExpect(jsonPath("$.slaPausedAt", notNullValue()));

        mockMvc.perform(post("/api/complaints/" + root.getId() + "/comments")
                        .header("Authorization", "Bearer " + nonHandlerL0Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(CreateCommentRequest.builder()
                                .body("INTERNAL: Valve crew delayed by 1 hour.")
                                .visibility(CommentVisibility.INTERNAL)
                                .build())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.visibility", is("INTERNAL")));

        // Citizen cannot post INTERNAL comments -> 403
        mockMvc.perform(post("/api/complaints/" + root.getId() + "/comments")
                        .header("Authorization", "Bearer " + citizenToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(CreateCommentRequest.builder()
                                .body("Sneaky internal")
                                .visibility(CommentVisibility.INTERNAL)
                                .build())))
                .andExpect(status().isForbidden());

        // Citizen replies with HTML text -> restores IN_PROGRESS + HTML escaped
        mockMvc.perform(post("/api/complaints/" + root.getId() + "/comments")
                        .header("Authorization", "Bearer " + citizenToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(CreateCommentRequest.builder()
                                .body("Gate <A&B> opposite bakery.")
                                .visibility(CommentVisibility.PUBLIC)
                                .build())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.message", containsString("&lt;A&amp;B&gt;")));

        assertEquals(ComplaintStatus.IN_PROGRESS, complaintRepository.findById(root.getId()).orElseThrow().getStatus());

        // 5. Field Officer complete without AFTER photo -> 422 MISSING_AFTER_PHOTO; cannot call reject -> 403
        // Drain any in-flight async notifications triggered by step 4 before snapshotting mail count
        int settledCount = greenMail.getReceivedMessages().length;
        long settleDeadline = System.currentTimeMillis() + 2000L;
        while (System.currentTimeMillis() < settleDeadline) {
            Thread.sleep(250);
            int latestCount = greenMail.getReceivedMessages().length;
            if (latestCount == settledCount) {
                break;
            }
            settledCount = latestCount;
        }
        int emailsBefore422 = settledCount;
        mockMvc.perform(post("/api/officer/complaints/" + root.getId() + "/complete")
                        .header("Authorization", "Bearer " + nonHandlerL0Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"completionReport\":\"Trying complete without photo\"}"))
                .andExpect(status().isUnprocessableEntity());
        mockMvc.perform(post("/api/officer/complaints/" + root.getId() + "/reject")
                        .header("Authorization", "Bearer " + nonHandlerL0Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"remarks\":\"Field officer cannot reject\"}"))
                .andExpect(status().isForbidden());
        assertEquals(emailsBefore422, greenMail.getReceivedMessages().length);

        // Upload AFTER photo (citizenVisible=false until Dept Head approves! Citizen probing gets 404!)
        byte[] afterPng = createPngBytes();
        MvcResult afterUpRes = mockMvc.perform(multipart("/api/officer/complaints/" + root.getId() + "/attachments")
                        .file(new MockMultipartFile("files", "after.png", "image/png", afterPng))
                        .param("type", "AFTER")
                        .header("Authorization", "Bearer " + nonHandlerL0Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].attachmentType", is("AFTER")))
                .andExpect(jsonPath("$[0].citizenVisible", is(false)))
                .andReturn();
        UUID afterAttId = UUID.fromString(objectMapper.readTree(afterUpRes.getResponse().getContentAsString()).get(0).get("id").asText());

        mockMvc.perform(get("/api/complaints/" + root.getId() + "/attachments/" + afterAttId)
                        .header("Authorization", "Bearer " + citizenToken))
                .andExpect(status().isNotFound());

        // Complete without report -> 422 MISSING_REPORT
        mockMvc.perform(post("/api/officer/complaints/" + root.getId() + "/complete")
                        .header("Authorization", "Bearer " + nonHandlerL0Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"completionReport\":\"   \"}"))
                .andExpect(status().isUnprocessableEntity());

        // Field Officer completes work -> raw AWAITING_REVIEW for officers, projected IN_PROGRESS for citizens!
        mockMvc.perform(post("/api/officer/complaints/" + root.getId() + "/complete")
                        .header("Authorization", "Bearer " + nonHandlerL0Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"completionReport\":\"Replaced fractured 4-inch tee joint.\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("AWAITING_REVIEW")))
                .andExpect(jsonPath("$.completionReport", is("Replaced fractured 4-inch tee joint.")));

        // Field Officer cannot self-approve when complaint is AWAITING_REVIEW -> 403
        mockMvc.perform(post("/api/officer/complaints/" + root.getId() + "/approve-resolution")
                        .header("Authorization", "Bearer " + nonHandlerL0Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"remarks\":\"Field officer cannot self-approve\"}"))
                .andExpect(status().isForbidden());

        // Citizen sees ONLY IN_PROGRESS (no raw status / citizenFacingStatus / AWAITING_REVIEW / unapproved AFTER photo)
        MvcResult citizenDuringReview = mockMvc.perform(get("/api/complaints/" + root.getId())
                        .header("Authorization", "Bearer " + citizenToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("IN_PROGRESS")))
                .andReturn();
        String duringReviewJson = citizenDuringReview.getResponse().getContentAsString();
        assertFalse(duringReviewJson.contains("AWAITING_REVIEW"), "Citizen JSON must NEVER leak AWAITING_REVIEW");
        assertFalse(duringReviewJson.contains("citizenFacingStatus"), "Citizen DTO must NOT include citizenFacingStatus field");
        assertFalse(duringReviewJson.contains(afterAttId.toString()), "Unapproved AFTER photo must be hidden from citizen");

        // Dept Head returns for rework -> IN_PROGRESS (internal only), citizen still sees IN_PROGRESS and ZERO rework text!
        mockMvc.perform(post("/api/officer/complaints/" + root.getId() + "/return-for-rework")
                        .header("Authorization", "Bearer " + l2WaterHeadToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"remarks\":\"Rework needed: flush hydrant pressure valve.\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("IN_PROGRESS")));

        String citListJson = mockMvc.perform(get("/api/complaints")
                        .header("Authorization", "Bearer " + citizenToken))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String citDetailAfterRework = mockMvc.perform(get("/api/complaints/" + root.getId())
                        .header("Authorization", "Bearer " + citizenToken))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String citNotifications = mockMvc.perform(get("/api/notifications")
                        .header("Authorization", "Bearer " + citizenToken))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        for (String citPayload : List.of(citListJson, citDetailAfterRework, citNotifications)) {
            assertFalse(citPayload.contains("AWAITING_REVIEW"), "Citizen responses must never leak AWAITING_REVIEW");
            assertFalse(citPayload.toLowerCase(Locale.ROOT).contains("rework"), "Citizen responses must never leak rework feedback");
            assertFalse(citPayload.contains("Valve crew delayed"), "Internal notes must never leak to citizen");
        }

        // Field Officer completes again -> AWAITING_REVIEW, Dept Head publishes update & approves resolution -> RESOLVED + AFTER visible!
        mockMvc.perform(post("/api/officer/complaints/" + root.getId() + "/complete")
                        .header("Authorization", "Bearer " + nonHandlerL0Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"completionReport\":\"Hydrant flushed and pressure tested.\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/officer/complaints/" + root.getId() + "/publish-update")
                        .header("Authorization", "Bearer " + l2WaterHeadToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"Water line flushing complete; final inspection cleared.\"}"))
                .andExpect(status().isOk());

        MvcResult resolveRes = mockMvc.perform(post("/api/officer/complaints/" + root.getId() + "/approve-resolution")
                        .header("Authorization", "Bearer " + l2WaterHeadToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(ApproveResolutionRequest.builder()
                                .remarks("Main line restored and verified by Water Department.")
                                .visibleAttachmentIds(List.of(afterAttId))
                                .build())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("RESOLVED")))
                .andExpect(jsonPath("$.resolvedAt", notNullValue()))
                .andReturn();

        // Approved AFTER photo is now visible to both owner and linked child citizen (200 OK)
        mockMvc.perform(get("/api/complaints/" + root.getId() + "/attachments/" + afterAttId)
                        .header("Authorization", "Bearer " + linkedCitizenToken))
                .andExpect(status().isOk());

        // 6. Verify child citizen sees RESOLVED status, parent timeline (privacy-safe role labels, ZERO internal/rework notes/emails)
        MvcResult childDetailRes = mockMvc.perform(get("/api/complaints/" + child.getId())
                        .header("Authorization", "Bearer " + linkedCitizenToken))
                .andExpect(status().isOk())
                .andReturn();
        String childJson = childDetailRes.getResponse().getContentAsString();
        ComplaintDetailDto childDto = objectMapper.readValue(childJson, ComplaintDetailDto.class);
        assertEquals(ComplaintStatus.RESOLVED, childDto.getStatus());
        assertFalse(childJson.contains("Valve crew delayed"), "INTERNAL comment leaked to citizen!");
        assertFalse(childJson.toLowerCase(Locale.ROOT).contains("rework"), "Rework remarks leaked to citizen!");
        assertFalse(childJson.contains("AWAITING_REVIEW"), "AWAITING_REVIEW leaked to citizen!");
        assertFalse(childJson.contains("wf.w30."), "Officer email leaked to citizen timeline!");
        assertTrue(childDto.getTimeline().stream().anyMatch(t -> "Field Officer".equals(t.getActorRoleLabel())));

        // 7. Reject path verification: Field Officer (L0) and Ward L1 supervisor get 403; Dept Head (L2) succeeds
        ComplaintSubmissionResponse toReject = submitComplaint(citizenToken, 13.1100, 80.2100,
                "Report on private indoor plumbing not municipal main.");
        mockMvc.perform(post("/api/officer/complaints/" + toReject.getId() + "/reject")
                        .header("Authorization", "Bearer " + l1WaterSupToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"remarks\":\"L1 cannot reject in V2\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/officer/complaints/" + toReject.getId() + "/reject")
                        .header("Authorization", "Bearer " + l2WaterHeadToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"remarks\":\"Outside municipal water network; private premises.\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("REJECTED")));

        // 8. Privacy JSON scan across ALL officer endpoints (L0/L1/L2 MUST NEVER see email/mobile/name)
        String queueJson = mockMvc.perform(get("/api/officer/complaints")
                        .header("Authorization", "Bearer " + l1WaterSupToken))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String detailL1Json = mockMvc.perform(get("/api/officer/complaints/" + root.getId())
                        .header("Authorization", "Bearer " + l1WaterSupToken))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String summaryJson = mockMvc.perform(get("/api/officer/dashboard-summary")
                        .header("Authorization", "Bearer " + l1WaterSupToken))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String resolveJson = resolveRes.getResponse().getContentAsString();

        for (String officerPayload : List.of(queueJson, detailL1Json, summaryJson, resolveJson)) {
            assertFalse(officerPayload.contains(CIT_EMAIL), "Full citizen email leaked to officer endpoint!");
            assertFalse(officerPayload.contains(CIT_MOBILE), "Full citizen mobile leaked to officer endpoint!");
            assertFalse(officerPayload.contains("9876543210"), "Unmasked mobile digits leaked to officer endpoint!");
            assertFalse(officerPayload.contains(CIT_NAME), "Citizen full name leaked to officer endpoint!");
        }

        // L3 & Admin see masked email & mobile for non-anonymous complaint, and NULL for anonymous complaint
        mockMvc.perform(get("/api/officer/complaints/" + root.getId())
                        .header("Authorization", "Bearer " + l3CommissionerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.citizenEmailMasked", is("p***@gmail.com")))
                .andExpect(jsonPath("$.citizenMobileMasked", is("98*****10")));

        rateLimitService.clearBucketsForTest();
        ComplaintSubmissionResponse anon = submitComplaint(citizenToken, 13.1150, 80.2150,
                "Anonymous report of open street valve cover.", true);
        mockMvc.perform(get("/api/officer/complaints/" + anon.getId())
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.citizenDisplayName", is("Anonymous citizen")))
                .andExpect(jsonPath("$.citizenEmailMasked").value(nullValue()))
                .andExpect(jsonPath("$.citizenMobileMasked").value(nullValue()));

        // 9. Role matrix & comment rate limit checks across new endpoints
        mockMvc.perform(post("/api/officer/complaints/" + root.getId() + "/reassign")
                        .header("Authorization", "Bearer " + nonHandlerL0Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(ReassignComplaintRequest.builder()
                                .targetOfficerId(assignedOfficerId).remarks("L0 attempt").build())))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/officer/complaints/" + root.getId() + "/resolve")
                        .header("Authorization", "Bearer " + citizenToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"remarks\":\"Citizen attempt\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/officer/complaints/" + root.getId() + "/reject")
                        .header("Authorization", "Bearer " + citizenToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"remarks\":\"Citizen attempt\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/officer/complaints/" + root.getId() + "/request-info")
                        .header("Authorization", "Bearer " + citizenToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"Citizen attempt\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(multipart("/api/officer/complaints/" + root.getId() + "/attachments")
                        .file(new MockMultipartFile("files", "bad.png", "image/png", afterPng))
                        .param("type", "BEFORE")
                        .header("Authorization", "Bearer " + nonHandlerL0Token))
                .andExpect(status().isBadRequest());

        // Comment rate limit (10/min per user): flood 11th comment -> 429
        rateLimitService.clearBucketsForTest();
        for (int i = 0; i < 10; i++) {
            mockMvc.perform(post("/api/complaints/" + root.getId() + "/comments")
                            .header("Authorization", "Bearer " + linkedCitizenToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"body\":\"Rate check #" + i + "\",\"visibility\":\"PUBLIC\"}"))
                    .andExpect(status().isCreated());
        }
        mockMvc.perform(post("/api/complaints/" + root.getId() + "/comments")
                        .header("Authorization", "Bearer " + linkedCitizenToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Rate check #11\",\"visibility\":\"PUBLIC\"}"))
                .andExpect(status().isTooManyRequests());

        // 10. Async emails arrived for assigned, awaiting-info, resolved, rejected (linked child reporter in Tamil too!)
        assertTrue(waitForEmails(6), "Expected async workflow emails across assigned, awaiting-info, resolved, rejected");
        for (MimeMessage msg : greenMail.getReceivedMessages()) {
            String body = String.valueOf(msg.getContent());
            assertFalse(body.contains("Burst water supply pipe"), "Description leaked into email");
            assertFalse(body.contains("Priya Sundaram"), "Citizen name leaked if unexpected");
        }

        // 11. REOPENED -> REJECTED requires citizen-facing reason and records admin audit log entry
        rateLimitService.clearBucketsForTest();
        Complaint resolvedRoot = complaintRepository.findById(root.getId()).orElseThrow();
        User priyaUser = userRepository.findByEmailIgnoreCase(CIT_EMAIL).orElseThrow();
        transactionTemplate.executeWithoutResult(tx -> stateMachine.transition(
                resolvedRoot,
                TransitionCommand.builder()
                        .event(ComplaintEvent.REOPEN)
                        .actor(ActorContext.builder().userId(priyaUser.getId()).role(Role.CITIZEN).build())
                        .remarks("Minor seepage started again after heavy rain.")
                        .build()));
        assertEquals(ComplaintStatus.REOPENED, complaintRepository.findById(root.getId()).orElseThrow().getStatus());

        mockMvc.perform(post("/api/officer/complaints/" + root.getId() + "/reject")
                        .header("Authorization", "Bearer " + l2WaterHeadToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"remarks\":\"   \"}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/officer/complaints/" + root.getId() + "/reject")
                        .header("Authorization", "Bearer " + l2WaterHeadToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"remarks\":\"Duplicate site inspection confirmed dry surface and closed permit.\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("REJECTED")));

        assertTrue(adminAuditLogRepository.findAll().stream()
                .anyMatch(a -> "REJECT_REOPENED_COMPLAINT".equals(a.getAction())
                        && root.getId().equals(a.getEntityId())),
                "REOPENED -> REJECTED must record an admin_audit_logs entry");
    }

    private boolean waitForEmails(int min) throws InterruptedException {
        for (int i = 0; i < 40; i++) {
            if (greenMail.getReceivedMessages().length >= min) {
                return true;
            }
            Thread.sleep(150);
        }
        return false;
    }

    private ComplaintSubmissionResponse submitComplaint(String token, double lat, double lng, String desc, boolean anon) throws Exception {
        CreateComplaintRequest req = CreateComplaintRequest.builder()
                .categoryId(waterCatId)
                .description(desc)
                .latitude(lat)
                .longitude(lng)
                .address("Ward 30 Main Road, Chennai")
                .addressSource(AddressSource.MANUAL)
                .isAnonymous(anon)
                .build();
        MockMultipartFile payload = new MockMultipartFile("payload", "payload.json",
                MediaType.APPLICATION_JSON_VALUE, objectMapper.writeValueAsBytes(req));
        MvcResult res = mockMvc.perform(multipart("/api/complaints")
                        .file(payload)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readValue(res.getResponse().getContentAsString(), ComplaintSubmissionResponse.class);
    }

    private ComplaintSubmissionResponse submitComplaint(String token, double lat, double lng, String desc) throws Exception {
        return submitComplaint(token, lat, lng, desc, false);
    }

    private byte[] createPngBytes() throws Exception {
        BufferedImage img = new BufferedImage(320, 240, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.GREEN);
        g.fillRect(0, 0, 320, 240);
        g.dispose();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        return baos.toByteArray();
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
        User u = ensureUser("Officer " + email, email, mobile, Role.OFFICER, "en");
        return officerRepository.findByUserId(u.getId()).orElseGet(() ->
                officerRepository.saveAndFlush(Officer.builder()
                        .user(u).departmentId(deptId).wardId(wardId).level(level).designation("L" + level).build()));
    }

    private User ensureUser(String name, String email, String mobile, Role role, String lang) {
        return userRepository.findByEmailIgnoreCase(email).orElseGet(() ->
                userRepository.saveAndFlush(User.builder()
                        .fullName(name).email(email).mobile(mobile)
                        .passwordHash(passwordEncoder.encode("WfPass#2026")).role(role)
                        .preferredLanguage(lang).isActive(true).build()));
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
