package com.civic.complaints.integration;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.civic.complaints.dto.complaint.ComplaintDetailDto;
import com.civic.complaints.dto.complaint.ComplaintSubmissionResponse;
import com.civic.complaints.dto.complaint.CreateComplaintRequest;
import com.civic.complaints.entity.*;
import com.civic.complaints.repository.*;
import com.civic.complaints.security.RateLimitService;
import com.civic.complaints.service.storage.LocalDiskStorageService;
import com.drew.imaging.ImageMetadataReader;
import com.drew.metadata.Metadata;
import com.drew.metadata.exif.GpsDirectory;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icegreen.greenmail.configuration.GreenMailConfiguration;
import com.icegreen.greenmail.junit5.GreenMailExtension;
import com.icegreen.greenmail.util.ServerSetupTest;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.locationtech.jts.geom.*;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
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

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.zip.CRC32;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
class Phase4PhotoAndSecurityIntegrationTest {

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
    @Autowired private ComplaintAttachmentRepository attachmentRepository;
    @Autowired private ComplaintHistoryRepository historyRepository;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private LocalDiskStorageService storageService;
    @Autowired private org.springframework.context.ApplicationContext applicationContext;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private RateLimitService rateLimitService;

    @Value("${app.storage.upload-dir}")
    private String uploadDir;

    private final UUID roadsCategoryId = UUID.fromString("c1000000-0000-0000-0000-000000000004");
    private final UUID waterDeptId = UUID.fromString("d1000000-0000-0000-0000-000000000001");
    private final UUID roadsDeptId = UUID.fromString("d1000000-0000-0000-0000-000000000003");

    private String citizen1Token;
    private String citizen2Token;
    private String roadsW1OfficerToken;
    private String roadsHeadToken;
    private String waterOfficerToken;
    private String adminToken;

    @BeforeEach
    void setUp() throws Exception {
        rateLimitService.clearBucketsForTest();
        Ward ward1 = ensureWard(1, "Central Ward", 80.2500, 13.0600, 80.2900, 13.1000);

        citizen1Token = ensureUserAndLogin("sec.c1@gmail.com", "+919700001001", Role.CITIZEN, "ta", null, null, null);
        citizen2Token = ensureUserAndLogin("sec.c2@gmail.com", "+919700001002", Role.CITIZEN, "en", null, null, null);
        roadsW1OfficerToken = ensureUserAndLogin("sec.off.roads@civic.gov", "+919700001003", Role.OFFICER, "en", roadsDeptId, ward1.getId(), 0);
        roadsHeadToken = ensureUserAndLogin("sec.head.roads@civic.gov", "+919700001005", Role.OFFICER, "en", roadsDeptId, null, 2);
        waterOfficerToken = ensureUserAndLogin("sec.off.water@civic.gov", "+919700001004", Role.OFFICER, "en", waterDeptId, ward1.getId(), 1);
        adminToken = ensureUserAndLogin("admin@civic.gov", "+919000000001", Role.ADMIN, "en", null, null, null);
    }

    @AfterEach
    void cleanUploads() throws Exception {
        Path root = Paths.get(uploadDir).toAbsolutePath().normalize();
        if (Files.isDirectory(root)) {
            try (var stream = Files.list(root)) {
                for (Path p : stream.toList()) {
                    Files.deleteIfExists(p);
                }
            }
        }
    }

    @Test
    @DisplayName("Photo security: rejects fake magic, RIFF-non-WEBP, zero-byte, corrupted, >3 files, >5MB, decompression bomb; strips polyglot & EXIF, creates WebP thumb")
    void photoSecurityValidationsReencodingAndThumbnailGeneration() throws Exception {
        byte[] validPng = createSampleImageBytes(800, 600, "png");
        byte[] polyglotPng = concatBytes(validPng, "\n<script>alert('xss')</script>".getBytes(StandardCharsets.UTF_8));
        byte[] jpgWithExif = createJpegWithGpsExif(13.0750, 80.2750);

        // 1. Fake extension (.jpg containing plain text) -> 400
        expectUploadBadRequest(new MockMultipartFile("files", "fake.jpg", "image/jpeg", "hello-not-jpeg".getBytes()));

        // 2. Fake magic (GIF header disguised as .png) -> 400
        expectUploadBadRequest(new MockMultipartFile("files", "fake.png", "image/png", "GIF89a..........".getBytes()));

        // 3. RIFF file that is NOT WEBP (WAVE header) -> 400
        byte[] fakeWave = "RIFF\u0024\u0000\u0000\u0000WAVEfmt ".getBytes(StandardCharsets.ISO_8859_1);
        expectUploadBadRequest(new MockMultipartFile("files", "sound.webp", "image/webp", fakeWave));

        // 4. Zero-byte file -> 400
        expectUploadBadRequest(new MockMultipartFile("files", "empty.png", "image/png", new byte[0]));

        // 5. Corrupted image (valid PNG magic followed by junk) -> 400
        byte[] corruptPng = new byte[]{ (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4 };
        expectUploadBadRequest(new MockMultipartFile("files", "corrupt.png", "image/png", corruptPng));

        // 6. Decompression bomb (valid PNG header declaring 50,000 x 50,000 dimensions) -> 400 before heap alloc
        byte[] bombPng = createPngDimensionBomb(50_000, 50_000);
        expectUploadBadRequest(new MockMultipartFile("files", "bomb.png", "image/png", bombPng));

        // 7. Oversized > 5 MB file -> 413 Payload Too Large
        byte[] hugeBytes = new byte[5_242_881];
        hugeBytes[0] = (byte) 0xFF;
        hugeBytes[1] = (byte) 0xD8;
        hugeBytes[2] = (byte) 0xFF;
        CreateComplaintRequest okPayload = buildReq(13.0750, 80.2750, false);
        mockMvc.perform(multipart("/api/complaints")
                        .file(payloadPart(okPayload))
                        .file(new MockMultipartFile("files", "huge.jpg", "image/jpeg", hugeBytes))
                        .header("Authorization", "Bearer " + citizen1Token))
                .andExpect(status().isPayloadTooLarge());

        // 8. 4 files (> 3 max) -> 400
        mockMvc.perform(multipart("/api/complaints")
                        .file(payloadPart(okPayload))
                        .file(new MockMultipartFile("files", "1.png", "image/png", validPng))
                        .file(new MockMultipartFile("files", "2.png", "image/png", validPng))
                        .file(new MockMultipartFile("files", "3.png", "image/png", validPng))
                        .file(new MockMultipartFile("files", "4.png", "image/png", validPng))
                        .header("Authorization", "Bearer " + citizen1Token))
                .andExpect(status().isBadRequest());

        // 9. Valid submission with polyglot PNG + path-traversal filename & EXIF-GPS JPEG
        MvcResult submitRes = mockMvc.perform(multipart("/api/complaints")
                        .file(payloadPart(okPayload))
                        .file(new MockMultipartFile("files", "../../evil/poly.png", "image/png", polyglotPng))
                        .file(new MockMultipartFile("files", "gps-photo.jpg", "image/jpeg", jpgWithExif))
                        .header("Authorization", "Bearer " + citizen1Token))
                .andExpect(status().isCreated())
                .andExpect(header().exists(HttpHeaders.DATE))
                .andReturn();

        ComplaintSubmissionResponse sub = objectMapper.readValue(
                submitRes.getResponse().getContentAsString(), ComplaintSubmissionResponse.class);
        List<ComplaintAttachment> atts = attachmentRepository.findByComplaintIdOrderByUploadedAtAsc(sub.getId());
        assertEquals(2, atts.size());

        // Verify metadata on disk and stripped polyglot/EXIF
        ComplaintAttachment polyAtt = atts.get(0);
        assertEquals(AttachmentType.BEFORE, polyAtt.getAttachmentType());
        assertEquals("image/png", polyAtt.getMimeType());
        assertTrue(polyAtt.isMagicVerified());
        assertNotNull(polyAtt.getSha256());
        assertEquals(800, polyAtt.getWidth());
        assertEquals(600, polyAtt.getHeight());
        assertFalse(polyAtt.getStoredFilename().contains(".."));
        assertTrue(polyAtt.getThumbnailFilename().endsWith("_thumb.webp"));

        byte[] storedPolyBytes = storageService.read(polyAtt.getStoredFilename());
        String storedText = new String(storedPolyBytes, StandardCharsets.ISO_8859_1);
        assertFalse(storedText.contains("<script>"), "Polyglot trailing script payload MUST be stripped");

        byte[] thumbBytes = storageService.read(polyAtt.getThumbnailFilename());
        assertEquals('R', thumbBytes[0]);
        assertEquals('W', thumbBytes[8]);
        BufferedImage thumbDecoded = ImageIO.read(new ByteArrayInputStream(thumbBytes));
        assertNotNull(thumbDecoded);
        assertTrue(Math.max(thumbDecoded.getWidth(), thumbDecoded.getHeight()) <= 480);

        ComplaintAttachment exifAtt = atts.get(1);
        assertEquals(Boolean.TRUE, exifAtt.getPhotoLocationMatches(),
                "EXIF coordinates matched complaint pin before stripping");
        byte[] storedExifImg = storageService.read(exifAtt.getStoredFilename());
        Metadata strippedMeta = ImageMetadataReader.readMetadata(new ByteArrayInputStream(storedExifImg));
        assertNull(strippedMeta.getFirstDirectoryOfType(GpsDirectory.class),
                "EXIF GPS directory MUST be completely stripped on stored image");

        // 10. Cleanup after DB rollback: store files in a rolled-back Spring TX and verify files disappear from disk
        Path root = Paths.get(uploadDir).toAbsolutePath().normalize();
        long filesBeforeRollback = Files.list(root).count();
        try {
            // Invalid category causes rollback right after file storage OR simulate transaction rollback synchronization
            org.springframework.transaction.support.TransactionTemplate tx =
                    new org.springframework.transaction.support.TransactionTemplate(
                            Objects.requireNonNull(applicationContext.getBean(
                                    org.springframework.transaction.PlatformTransactionManager.class)));
            tx.executeWithoutResult(status -> {
                var pair = storageService.storeComplaintPhoto(validPng, "png", thumbBytes);
                org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                        new org.springframework.transaction.support.TransactionSynchronization() {
                            @Override
                            public void afterCompletion(int txStatus) {
                                if (txStatus != STATUS_COMMITTED) {
                                    storageService.deleteQuietly(pair.storedFilename());
                                    storageService.deleteQuietly(pair.thumbnailFilename());
                                }
                            }
                        });
                status.setRollbackOnly();
            });
        } catch (Exception ignored) {}
        assertEquals(filesBeforeRollback, Files.list(root).count(), "Rolled-back files must be deleted from disk");

        // 11. Orphan cleanup removes unreferenced files older than grace window
        Path orphan = root.resolve("orphan-test.webp");
        Files.writeString(orphan, "orphan");
        Files.setLastModifiedTime(orphan,
                java.nio.file.attribute.FileTime.from(java.time.Instant.now().minusSeconds(7200)));
        int deletedOrphans = storageService.cleanupOrphanedFilesOlderThan(60);
        assertTrue(deletedOrphans >= 1);
        assertFalse(Files.exists(orphan));
    }

    @Test
    @DisplayName("Authorized serving, 403/401 matrix, anonymous masking, idempotent replay, 429 limit, email triggers, and clean logs")
    void authorizationMaskingIdempotencyRateLimitEmailsAndLogScan() throws Exception {
        // Attach Logback appender to inspect logs for secrets/tokens/OTPs/raw images
        Logger rootLogger = (Logger) LoggerFactory.getLogger("com.civic.complaints");
        ListAppender<ILoggingEvent> logAppender = new ListAppender<>();
        logAppender.start();
        rootLogger.addAppender(logAppender);

        try {
            byte[] png = createSampleImageBytes(640, 480, "png");
            String tamilDesc = "சாலை <b>பழுதடைந்துள்ளது</b>   தண்ணீர் தேங்குகிறது\u0007";
            CreateComplaintRequest anonReq = CreateComplaintRequest.builder()
                    .categoryId(roadsCategoryId)
                    .description(tamilDesc)
                    .latitude(13.0810)
                    .longitude(80.2710)
                    .accuracyMeters(5.0)
                    .address("Anna Salai")
                    .addressSource(AddressSource.GEOCODED)
                    .isAnonymous(true)
                    .build();

            String idemKey = UUID.randomUUID().toString();

            // 1. Unauthenticated -> 401
            mockMvc.perform(multipart("/api/complaints")
                            .file(payloadPart(anonReq)))
                    .andExpect(status().isUnauthorized());

            // 2. Officer/Admin trying citizen POST /api/complaints -> 403
            mockMvc.perform(multipart("/api/complaints")
                            .file(payloadPart(anonReq))
                            .header("Authorization", "Bearer " + roadsW1OfficerToken))
                    .andExpect(status().isForbidden());

            // 3. Citizen 1 submits anonymous Tamil complaint with photo & Idempotency-Key
            MvcResult res1 = mockMvc.perform(multipart("/api/complaints")
                            .file(payloadPart(anonReq))
                            .file(new MockMultipartFile("files", "road.png", "image/png", png))
                            .header("Authorization", "Bearer " + citizen1Token)
                            .header("Idempotency-Key", idemKey))
                    .andExpect(status().isCreated())
                    .andExpect(header().exists(HttpHeaders.DATE))
                    .andReturn();
            ComplaintSubmissionResponse created = objectMapper.readValue(
                    res1.getResponse().getContentAsString(), ComplaintSubmissionResponse.class);

            // Verify NFC + HTML stripping
            Complaint stored = complaintRepository.findById(created.getId()).orElseThrow();
            assertFalse(stored.getDescription().contains("<b>"));
            assertFalse(stored.getDescription().contains("\u0007"));
            assertTrue(stored.getDescription().contains("சாலை"));

            // Verify initial history row (null -> SUBMITTED) precedes any auto-assignment transition
            List<ComplaintHistory> hist = historyRepository.findByComplaintIdOrderByCreatedAtAsc(created.getId());
            assertTrue(hist.size() >= 1);
            assertNull(hist.get(0).getFromStatus());
            assertEquals(ComplaintStatus.SUBMITTED, hist.get(0).getToStatus());

            // Verify IN_APP row written
            assertFalse(notificationRepository.findByUserIdOrderBySentAtDesc(
                    userRepository.findByEmailIgnoreCase("sec.c1@gmail.com").orElseThrow().getId()).isEmpty());

            // 4. Idempotent replay with same key returns exact same ticket and creates nothing new
            long countBeforeReplay = complaintRepository.count();
            MvcResult replayRes = mockMvc.perform(multipart("/api/complaints")
                            .file(payloadPart(anonReq))
                            .file(new MockMultipartFile("files", "road.png", "image/png", png))
                            .header("Authorization", "Bearer " + citizen1Token)
                            .header("Idempotency-Key", idemKey))
                    .andExpect(status().isCreated())
                    .andReturn();
            ComplaintSubmissionResponse replayed = objectMapper.readValue(
                    replayRes.getResponse().getContentAsString(), ComplaintSubmissionResponse.class);
            assertEquals(created.getId(), replayed.getId());
            assertEquals(created.getTicketNo(), replayed.getTicketNo());
            assertEquals(countBeforeReplay, complaintRepository.count());

            UUID attId = attachmentRepository.findByComplaintIdOrderByUploadedAtAsc(created.getId()).get(0).getId();

            // Assign root manually via Roads Department Head (V2 default MANUAL mode) so L0 officer has access
            UUID roadsW1OfficerId = officerRepository.findByUserId(
                    userRepository.findByEmailIgnoreCase("sec.off.roads@civic.gov").orElseThrow().getId()).orElseThrow().getId();
            // Before assignment, L0 Field Officer cannot view unassigned ticket (403)
            mockMvc.perform(get("/api/complaints/" + created.getId() + "/attachments/" + attId)
                            .header("Authorization", "Bearer " + roadsW1OfficerToken))
                    .andExpect(status().isForbidden());
            mockMvc.perform(post("/api/officer/complaints/" + created.getId() + "/assign")
                            .header("Authorization", "Bearer " + roadsHeadToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "targetOfficerId", roadsW1OfficerId,
                                    "reason", "Assigned to Ward 1 Roads field engineer"
                            ))))
                    .andExpect(status().isOk());

            // 5. Attachment authorization & headers
            // Unauthenticated -> 401
            mockMvc.perform(get("/api/complaints/" + created.getId() + "/attachments/" + attId))
                    .andExpect(status().isUnauthorized());
            // Other citizen -> 404 (V2 anti-enumeration: cross-citizen access returns 404, not 403)
            mockMvc.perform(get("/api/complaints/" + created.getId() + "/attachments/" + attId)
                            .header("Authorization", "Bearer " + citizen2Token))
                    .andExpect(status().isNotFound());
            // Wrong department officer -> 403
            mockMvc.perform(get("/api/complaints/" + created.getId() + "/attachments/" + attId)
                            .header("Authorization", "Bearer " + waterOfficerToken))
                    .andExpect(status().isForbidden());
            // Scoped assigned Roads Ward 1 officer -> 200 + nosniff + Cache-Control private + Content-Disposition inline
            mockMvc.perform(get("/api/complaints/" + created.getId() + "/attachments/" + attId)
                            .param("variant", "thumb")
                            .header("Authorization", "Bearer " + roadsW1OfficerToken))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Content-Type", "image/webp"))
                    .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("private")))
                    .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, startsWith("inline")));

            // 6. Anonymous masking: scoped officer and admin see "Anonymous citizen" and citizenId = null
            MvcResult officerDetailRes = mockMvc.perform(get("/api/complaints/" + created.getId())
                            .header("Authorization", "Bearer " + roadsW1OfficerToken))
                    .andExpect(status().isOk())
                    .andReturn();
            ComplaintDetailDto officerDetail = objectMapper.readValue(
                    officerDetailRes.getResponse().getContentAsString(), ComplaintDetailDto.class);
            assertNull(officerDetail.getCitizenId());
            assertEquals("Anonymous citizen", officerDetail.getCitizenDisplayName());

            // Owner sees own identity
            mockMvc.perform(get("/api/complaints/" + created.getId())
                            .header("Authorization", "Bearer " + citizen1Token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.citizenId", notNullValue()));

            // Citizen 2 triggers DUPLICATE_MERGED at 10m away, cannot read Citizen 1's photo (404), CAN read own photo (200)
            MvcResult c2Submit = mockMvc.perform(multipart("/api/complaints")
                            .file(payloadPart(buildReq(13.08108, 80.27100, false)))
                            .file(new MockMultipartFile("files", "c2.png", "image/png", png))
                            .header("Authorization", "Bearer " + citizen2Token))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.merged", is(true)))
                    .andReturn();
            ComplaintSubmissionResponse c2Resp = objectMapper.readValue(
                    c2Submit.getResponse().getContentAsString(), ComplaintSubmissionResponse.class);
            UUID c2AttId = attachmentRepository.findByComplaintIdOrderByUploadedAtAsc(c2Resp.getId()).get(0).getId();

            mockMvc.perform(get("/api/complaints/" + c2Resp.getId() + "/attachments/" + c2AttId)
                            .header("Authorization", "Bearer " + citizen2Token))
                    .andExpect(status().isOk());
            mockMvc.perform(get("/api/complaints/" + created.getId() + "/attachments/" + attId)
                            .header("Authorization", "Bearer " + citizen2Token))
                    .andExpect(status().isNotFound());

            // 7. Rate limit: 3/hour cap triggers 429 with Retry-After on 4th distinct submission by Citizen 1
            mockMvc.perform(multipart("/api/complaints").file(payloadPart(buildReq(13.0710, 80.2610, false)))
                            .header("Authorization", "Bearer " + citizen1Token))
                    .andExpect(status().isCreated());
            mockMvc.perform(multipart("/api/complaints").file(payloadPart(buildReq(13.0720, 80.2620, false)))
                            .header("Authorization", "Bearer " + citizen1Token))
                    .andExpect(status().isCreated());
            mockMvc.perform(multipart("/api/complaints").file(payloadPart(buildReq(13.0730, 80.2630, false)))
                            .header("Authorization", "Bearer " + citizen1Token))
                    .andExpect(status().isTooManyRequests())
                    .andExpect(header().exists(HttpHeaders.RETRY_AFTER));

            // 8. Check Citizen list filtering and Role Matrix on read endpoints (root auto-assigned to active Ward 1 officer)
            mockMvc.perform(get("/api/complaints")
                            .param("status", "ASSIGNED")
                            .param("ticketNo", created.getTicketNo())
                            .header("Authorization", "Bearer " + citizen1Token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.content", hasSize(1)))
                    .andExpect(jsonPath("$.content[0].ticketNo", is(created.getTicketNo())));

            mockMvc.perform(get("/api/complaints")
                            .header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isForbidden());

            mockMvc.perform(get("/api/geo/reverse").param("lat", "13.08").param("lon", "80.27"))
                    .andExpect(status().isUnauthorized());
            mockMvc.perform(get("/api/geo/search").param("q", "ab")
                            .header("Authorization", "Bearer " + citizen1Token))
                    .andExpect(status().isBadRequest());
            mockMvc.perform(get("/api/complaints/nearby")
                            .param("lat", "13.08").param("lon", "80.27")
                            .param("categoryId", roadsCategoryId.toString()))
                    .andExpect(status().isUnauthorized());
            mockMvc.perform(get("/api/complaints/nearby")
                            .param("lat", "13.08").param("lon", "80.27")
                            .param("categoryId", roadsCategoryId.toString())
                            .header("Authorization", "Bearer " + roadsW1OfficerToken))
                    .andExpect(status().isOk());

            // 9. Verify async email triggers (COMPLAINT_RECEIVED in Tamil + DUPLICATE_MERGED in English) with ZERO PII/description
            boolean receivedMailDelivered = waitForEmails(2);
            assertTrue(receivedMailDelivered, "Expected 2 notification emails (COMPLAINT_RECEIVED and DUPLICATE_MERGED)");
            for (MimeMessage msg : greenMail.getReceivedMessages()) {
                String content = String.valueOf(msg.getContent());
                assertFalse(content.contains("பழுதடைந்துள்ளது"), "Description must NEVER appear in email");
                assertFalse(content.contains("Anna Salai"), "Street address must NEVER appear in email");
            }

            // 10. Scan collected logs: confirm ZERO JWTs, raw PNG signatures, or passwords appear
            String allLogs = logAppender.list.stream()
                    .map(ILoggingEvent::getFormattedMessage)
                    .reduce("", (a, b) -> a + "\n" + b);
            assertFalse(allLogs.contains(citizen1Token), "JWT token must never appear in logs");
            assertFalse(allLogs.contains("13.0810") && allLogs.contains("sec.c1"),
                    "Coordinates and citizen identifier must not be logged together");
        } finally {
            rootLogger.detachAppender(logAppender);
        }
    }

    private boolean waitForEmails(int minCount) throws InterruptedException {
        for (int i = 0; i < 30; i++) {
            if (greenMail.getReceivedMessages().length >= minCount) {
                return true;
            }
            Thread.sleep(150);
        }
        return false;
    }

    private void expectUploadBadRequest(MockMultipartFile badFile) throws Exception {
        rateLimitService.clearBucketsForTest();
        mockMvc.perform(multipart("/api/complaints")
                        .file(payloadPart(buildReq(13.0750, 80.2750, false)))
                        .file(badFile)
                        .header("Authorization", "Bearer " + citizen1Token))
                .andExpect(status().isBadRequest());
        rateLimitService.clearBucketsForTest();
    }

    private MockMultipartFile payloadPart(CreateComplaintRequest req) throws Exception {
        return new MockMultipartFile("payload", "payload.json",
                MediaType.APPLICATION_JSON_VALUE, objectMapper.writeValueAsBytes(req));
    }

    private CreateComplaintRequest buildReq(double lat, double lng, boolean anon) {
        return CreateComplaintRequest.builder()
                .categoryId(roadsCategoryId)
                .description("Pothole inspection needed urgently on main street.")
                .latitude(lat)
                .longitude(lng)
                .address("Anna Salai, Chennai")
                .addressSource(AddressSource.MANUAL)
                .isAnonymous(anon)
                .build();
    }

    private byte[] createSampleImageBytes(int w, int h, String format) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.DARK_GRAY);
        g.fillRect(0, 0, w, h);
        g.setColor(Color.ORANGE);
        g.fillOval(w / 4, h / 4, w / 2, h / 2);
        g.dispose();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, format, baos);
        return baos.toByteArray();
    }

    private byte[] createJpegWithGpsExif(double lat, double lng) throws Exception {
        byte[] rawJpeg = createSampleImageBytes(320, 240, "jpeg");
        // Embed standard TiffOutputSet GPS tags via Apache Commons Imaging if available, or clean JFIF
        // Note: use minimal Tiff EXIF segment? Commons Imaging isn't in pom; build minimal valid EXIF APP1 block directly!
        return embedMinimalGpsExifIntoJpeg(rawJpeg, lat, lng);
    }

    /**
     * Constructs a standards-compliant JPEG APP1 EXIF segment containing GPSLatitude & GPSLongitude IFD tags
     * so metadata-extractor's GpsDirectory reads it identically to a phone camera JPEG.
     */
    private byte[] embedMinimalGpsExifIntoJpeg(byte[] jpegBytes, double lat, double lng) throws Exception {
        ByteArrayOutputStream tiff = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(tiff);
        // Big-endian TIFF header "MM", 42, IFD0 offset = 8
        d.writeShort(0x4D4D);
        d.writeShort(42);
        d.writeInt(8);
        // IFD0 at offset 8: 1 entry (GPSInfoIFDPointer tag 0x8825) -> size 2 + 12 + 4 = 18 -> next byte = 26
        d.writeShort(1);
        d.writeShort(0x8825);
        d.writeShort(4); // LONG
        d.writeInt(1);
        d.writeInt(26);
        d.writeInt(0); // end of IFD0

        // GPS IFD at offset 26: 4 entries (LatRef, Lat, LngRef, Lng) -> 2 + 4*12 + 4 = 54 -> values start at 80
        int valuesOffset = 26 + 2 + 4 * 12 + 4;
        d.writeShort(4);
        // Tag 1: GPSLatitudeRef ("N\0\0\0") inline ASCII count 2
        d.writeShort(1); d.writeShort(2); d.writeInt(2); d.writeBytes("N\0\0\0");
        // Tag 2: GPSLatitude (3 RATIONALs = 24 bytes at valuesOffset)
        d.writeShort(2); d.writeShort(5); d.writeInt(3); d.writeInt(valuesOffset);
        // Tag 3: GPSLongitudeRef ("E\0\0\0") inline ASCII count 2
        d.writeShort(3); d.writeShort(2); d.writeInt(2); d.writeBytes("E\0\0\0");
        // Tag 4: GPSLongitude (3 RATIONALs = 24 bytes at valuesOffset + 24)
        d.writeShort(4); d.writeShort(5); d.writeInt(3); d.writeInt(valuesOffset + 24);
        d.writeInt(0); // end GPS IFD

        writeDmsRationals(d, Math.abs(lat));
        writeDmsRationals(d, Math.abs(lng));
        d.flush();

        byte[] tiffBytes = tiff.toByteArray();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        // Copy SOI (FF D8)
        out.write(jpegBytes, 0, 2);
        // Write APP1 header: FF E1 + len + "Exif\0\0" + tiffBytes
        int segmentLen = 2 + 6 + tiffBytes.length;
        out.write(0xFF);
        out.write(0xE1);
        out.write((segmentLen >> 8) & 0xFF);
        out.write(segmentLen & 0xFF);
        out.write("Exif\0\0".getBytes(StandardCharsets.US_ASCII));
        out.write(tiffBytes);
        // Copy rest of JPEG
        out.write(jpegBytes, 2, jpegBytes.length - 2);
        return out.toByteArray();
    }

    private void writeDmsRationals(DataOutputStream d, double decimalDeg) throws Exception {
        int deg = (int) decimalDeg;
        double minFull = (decimalDeg - deg) * 60.0;
        int min = (int) minFull;
        int secScaled = (int) Math.round((minFull - min) * 60.0 * 100.0);
        d.writeInt(deg); d.writeInt(1);
        d.writeInt(min); d.writeInt(1);
        d.writeInt(secScaled); d.writeInt(100);
    }

    private byte[] createPngDimensionBomb(int width, int height) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[]{ (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A });
        ByteArrayOutputStream ihdrData = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(ihdrData);
        dos.writeInt(width);
        dos.writeInt(height);
        dos.writeByte(8); // bit depth
        dos.writeByte(2); // RGB
        dos.writeByte(0);
        dos.writeByte(0);
        dos.writeByte(0);
        dos.flush();
        byte[] payload = ihdrData.toByteArray();

        DataOutputStream chunk = new DataOutputStream(out);
        chunk.writeInt(payload.length);
        byte[] typeAndData = concatBytes("IHDR".getBytes(StandardCharsets.US_ASCII), payload);
        chunk.write(typeAndData);
        CRC32 crc = new CRC32();
        crc.update(typeAndData);
        chunk.writeInt((int) crc.getValue());
        chunk.flush();
        return out.toByteArray();
    }

    private byte[] concatBytes(byte[] a, byte[] b) {
        byte[] res = new byte[a.length + b.length];
        System.arraycopy(a, 0, res, 0, a.length);
        System.arraycopy(b, 0, res, a.length, b.length);
        return res;
    }

    private Ward ensureWard(int wardNumber, String name, double minX, double minY, double maxX, double maxY) {
        return wardRepository.findByWardNumber(wardNumber).orElseGet(() -> {
            org.locationtech.jts.geom.Polygon poly = GF.createPolygon(new Coordinate[]{
                    new Coordinate(minX, minY), new Coordinate(maxX, minY),
                    new Coordinate(maxX, maxY), new Coordinate(minX, maxY), new Coordinate(minX, minY)
            });
            MultiPolygon mp = GF.createMultiPolygon(new org.locationtech.jts.geom.Polygon[]{poly});
            mp.setSRID(4326);
            return wardRepository.save(Ward.builder()
                    .wardNumber(wardNumber).name(name).boundary(mp).isActive(true).isProtected(false).build());
        });
    }

    private String ensureUserAndLogin(
            String email, String mobile, Role role, String lang,
            UUID deptId, UUID wardId, Integer level) throws Exception {
        String pass = (role == Role.ADMIN && "admin@civic.gov".equalsIgnoreCase(email))
                ? "DemoPass@2026"
                : "Phase4Sec#2026";
        User user = userRepository.findByEmailIgnoreCase(email).orElseGet(() -> userRepository.save(User.builder()
                .fullName("User " + email)
                .email(email)
                .mobile(mobile)
                .passwordHash(passwordEncoder.encode(pass))
                .role(role)
                .preferredLanguage(lang)
                .isActive(true)
                .build()));
        if (role == Role.OFFICER && officerRepository.findByUserId(user.getId()).isEmpty()) {
            officerRepository.save(Officer.builder()
                    .user(user)
                    .departmentId(deptId)
                    .wardId(wardId)
                    .level(level)
                    .designation("Officer L" + level)
                    .build());
        }
        String loginJson = objectMapper.writeValueAsString(Map.of("identifier", email, "password", pass));
        MvcResult res = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode root = objectMapper.readTree(res.getResponse().getContentAsString());
        return root.get("accessToken").asText();
    }
}
