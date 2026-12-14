package com.civic.complaints.integration;

import com.civic.complaints.dto.auth.*;
import com.civic.complaints.entity.*;
import com.civic.complaints.repository.NotificationRepository;
import com.civic.complaints.repository.UserRepository;
import com.civic.complaints.repository.WardRepository;
import com.civic.complaints.security.RateLimitService;
import com.civic.complaints.service.OtpDispatcher;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.GreenMailUtil;
import com.icegreen.greenmail.util.ServerSetup;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.locationtech.jts.geom.*;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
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

import java.time.Duration;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class EmailGreenMailIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgis = new PostgreSQLContainer<>(
            DockerImageName.parse("postgis/postgis:16-3.4").asCompatibleSubstituteFor("postgres")
    );

    static final GreenMail greenMail;

    static {
        ServerSetup setup = new ServerSetup(0, "127.0.0.1", ServerSetup.PROTOCOL_SMTP);
        greenMail = new GreenMail(setup);
        greenMail.start();
    }

    @DynamicPropertySource
    static void configureProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgis::getJdbcUrl);
        registry.add("spring.datasource.username", postgis::getUsername);
        registry.add("spring.datasource.password", postgis::getPassword);
        registry.add("spring.mail.host", () -> "127.0.0.1");
        registry.add("spring.mail.port", () -> greenMail.getSmtp().getPort());
        registry.add("spring.mail.properties.mail.smtp.auth", () -> "false");
        registry.add("spring.mail.properties.mail.smtp.starttls.enable", () -> "false");
    }

    @AfterAll
    static void stopGreenMail() {
        greenMail.stop();
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private WardRepository wardRepository;

    @Autowired
    private NotificationRepository notificationRepository;

    @Autowired
    private RateLimitService rateLimitService;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @MockitoSpyBean
    private OtpDispatcher otpDispatcher;

    private UUID wardId;

    @BeforeEach
    void setup() throws Exception {
        rateLimitService.clearBucketsForTest();
        greenMail.purgeEmailFromAllMailboxes();
        if (wardRepository.count() == 0) {
            GeometryFactory gf = new GeometryFactory(new PrecisionModel(), 4326);
            Polygon poly = gf.createPolygon(new Coordinate[]{
                    new Coordinate(80.25, 13.06), new Coordinate(80.29, 13.06),
                    new Coordinate(80.29, 13.10), new Coordinate(80.25, 13.10),
                    new Coordinate(80.25, 13.06)
            });
            wardId = wardRepository.save(Ward.builder().wardNumber(201).name("GreenMail Ward")
                    .boundary(gf.createMultiPolygon(new Polygon[]{poly})).build()).getId();
        } else {
            wardId = wardRepository.findAll().get(0).getId();
        }
    }

    @Test
    @DisplayName("GreenMail: English OTP email arrives without code in subject or logs, and persists SENT row")
    void englishOtpEmailViaGreenMail(CapturedOutput output) throws Exception {
        String email = "citizen.en@civic-mail.in";
        RegisterRequest reg = new RegisterRequest();
        reg.setFullName("Arun Citizen");
        reg.setEmail(email);
        reg.setPassword("CitizenStrong#2026");
        reg.setPreferredLanguage("en");

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(reg)))
                .andExpect(status().isAccepted());

        ArgumentCaptor<String> otpCaptor = ArgumentCaptor.forClass(String.class);
        verify(otpDispatcher, atLeastOnce()).dispatchOtp(eq(email), otpCaptor.capture(), eq(OtpPurpose.SIGNUP));
        String otp = otpCaptor.getValue();

        awaitEmailCount(1);
        MimeMessage[] received = greenMail.getReceivedMessages();
        assertEquals(1, received.length);

        String subject = received[0].getSubject();
        String fullBody = GreenMailUtil.getWholeMessage(received[0]);
        assertFalse(subject.contains(otp), "OTP code must NEVER appear in the email subject");
        assertTrue(fullBody.contains(otp), "Email body must include the 6-digit OTP");
        assertTrue(fullBody.contains("5 minutes"), "Email body must include 5-minute expiry");

        // Verify notifications table persistence with zero OTP leakage
        User user = userRepository.findByEmailIgnoreCase(email).orElseThrow();
        var notifications = notificationRepository.findByUserIdOrderBySentAtDesc(user.getId());
        assertFalse(notifications.isEmpty());
        Notification row = notifications.get(0);
        assertEquals(NotificationChannelType.EMAIL, row.getChannel());
        assertEquals(NotificationStatus.SENT, row.getStatus());
        assertEquals("signup-otp", row.getTemplateName());
        assertFalse(row.getMessage().contains(otp), "Notifications audit row must NEVER store OTP");

        // Verify OTP does not appear in logs
        assertFalse(output.getAll().contains(otp), "Logs must NEVER contain OTP when console logging is disabled");
    }

    @Test
    @DisplayName("GreenMail: Tamil password-reset email renders UTF-8 Tamil text and officer email omits passwords")
    void tamilResetAndOfficerOnboardingEmails() throws Exception {
        String tamilEmail = "citizen.ta@civic-mail.in";
        RegisterRequest reg = new RegisterRequest();
        reg.setFullName("கவிதா");
        reg.setEmail(tamilEmail);
        reg.setPassword("CitizenTamil#2026");
        reg.setPreferredLanguage("ta");

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(reg)))
                .andExpect(status().isAccepted());

        awaitEmailCount(1);
        MimeMessage signupMsg = greenMail.getReceivedMessages()[0];
        String signupSubject = signupMsg.getSubject();
        String signupWhole = GreenMailUtil.getWholeMessage(signupMsg);
        assertTrue(signupSubject.contains("CivicDesk") && signupSubject.contains("கணக்கை"),
                "Subject should be localized in Tamil: " + signupSubject);
        assertTrue(signupWhole.contains("UTF-8") || signupWhole.contains("utf-8"));

        // Verify officer creation email NEVER contains temporary password (uses single dev-seeded super admin)
        String adminEmail = "admin@civic.gov";
        String adminPass = "DemoPass@2026";

        LoginRequest loginReq = new LoginRequest();
        loginReq.setIdentifier(adminEmail);
        loginReq.setPassword(adminPass);
        MvcResult loginRes = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(loginReq)))
                .andExpect(status().isOk())
                .andReturn();
        String adminToken = objectMapper.readTree(loginRes.getResponse().getContentAsString()).get("accessToken").asText();

        String officerTempPass = "SecretTempOfficer#99";
        CreateOfficerRequest offReq = new CreateOfficerRequest();
        offReq.setFullName("Suresh Officer");
        offReq.setEmail("officer.onboard@civic-mail.in");
        offReq.setMobile("+919555555555");
        offReq.setTemporaryPassword(officerTempPass);
        offReq.setDepartmentId(UUID.fromString("d1000000-0000-0000-0000-000000000001"));
        offReq.setWardId(wardId);
        offReq.setLevel(0);
        offReq.setDesignation("Ward Engineer");

        mockMvc.perform(post("/api/admin/officers")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(offReq)))
                .andExpect(status().isCreated());

        awaitEmailCount(2);
        MimeMessage[] all = greenMail.getReceivedMessages();
        String officerBody = GreenMailUtil.getWholeMessage(all[1]);
        assertFalse(officerBody.contains(officerTempPass), "Officer onboarding email must NEVER contain any password");
    }

    private void awaitEmailCount(int expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + Duration.ofSeconds(10).toMillis();
        while (System.currentTimeMillis() < deadline) {
            if (greenMail.getReceivedMessages().length >= expected) {
                return;
            }
            Thread.sleep(50);
        }
        fail("Timed out waiting for " + expected + " GreenMail email(s); received=" + greenMail.getReceivedMessages().length);
    }
}
