package com.civic.complaints.service.admin;

import com.civic.complaints.controller.AdminUlbController;
import com.civic.complaints.controller.AdminWardController;
import com.civic.complaints.controller.PublicWardController;
import com.civic.complaints.controller.WardController;
import com.civic.complaints.dto.admin.WardDtos.*;
import com.civic.complaints.entity.Ulb;
import com.civic.complaints.entity.Ward;
import com.civic.complaints.exception.ConflictException;
import com.civic.complaints.repository.UlbRepository;
import com.civic.complaints.repository.WardRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.locationtech.jts.geom.*;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class WardAdminServiceAndLookupTest {

    private static final GeometryFactory GF = new GeometryFactory(new PrecisionModel(), 4326);

    private Ulb chennai;
    private Ward ward170;
    private Ward protected99;
    private long activeOfficersCount;
    private long complaintsCount;
    private boolean deletedCalled;
    private final List<String> auditActions = new ArrayList<>();
    private Double capturedSimplifyTolerance;

    private WardAdminService service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        chennai = Ulb.builder()
                .id(UUID.randomUUID())
                .ulbCode("803339")
                .name("Chennai")
                .districtName("Chennai")
                .districtCode("603")
                .stateCode("33")
                .build();

        ward170 = Ward.builder()
                .id(UUID.randomUUID())
                .ulb(chennai)
                .wardNumber(170)
                .wardCode("170")
                .name("Ward 170")
                .sourceName("170")
                .sourceStatus("APPROVED")
                .boundary(sampleRect(80.24, 13.00, 80.26, 13.02))
                .areaSqKm(new BigDecimal("2.7028"))
                .minLat(13.00)
                .maxLat(13.02)
                .minLng(80.24)
                .maxLng(80.26)
                .centroidLat(13.01)
                .centroidLng(80.25)
                .isActive(true)
                .isProtected(false)
                .version(1)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();

        protected99 = Ward.builder()
                .id(UUID.randomUUID())
                .wardNumber(99)
                .name("Unassigned")
                .areaSqKm(BigDecimal.ZERO)
                .isActive(true)
                .isProtected(true)
                .version(0)
                .build();

        activeOfficersCount = 0L;
        complaintsCount = 0L;
        deletedCalled = false;
        auditActions.clear();
        capturedSimplifyTolerance = null;

        WardRepository wardRepo = (WardRepository) Proxy.newProxyInstance(
                WardRepository.class.getClassLoader(),
                new Class<?>[]{WardRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "findActiveWardByPoint" -> {
                        double lng = (double) args[0];
                        double lat = (double) args[1];
                        boolean matches = lng >= 80.24 && lng <= 80.26 && lat >= 13.00 && lat <= 13.02;
                        yield matches ? Optional.of(ward170) : Optional.empty();
                    }
                    case "findFirstByIsProtectedTrue" -> Optional.of(protected99);
                    case "findByWardNumber" -> Optional.of(protected99);
                    case "findByIdWithUlb", "findById" -> {
                        UUID id = (UUID) args[0];
                        if (id.equals(ward170.getId())) yield Optional.of(ward170);
                        if (id.equals(protected99.getId())) yield Optional.of(protected99);
                        yield Optional.empty();
                    }
                    case "findAll" -> {
                        Pageable p = (Pageable) args[1];
                        yield new PageImpl<>(List.of(ward170), p, 1);
                    }
                    case "findSimplifiedGeoJsonByIds" -> {
                        capturedSimplifyTolerance = (double) args[1];
                        String simplifiedJson = "{\"type\":\"MultiPolygon\",\"coordinates\":[[[[80.24,13.0],[80.26,13.0],[80.26,13.02],[80.24,13.02],[80.24,13.0]]]]}";
                        yield Collections.singletonList(new Object[]{ward170.getId().toString(), simplifiedJson});
                    }
                    case "findSimplifiedFeatureCollectionGeoJson" ->
                            "{\"type\":\"FeatureCollection\",\"features\":[{\"type\":\"Feature\",\"id\":\"" + ward170.getId()
                                    + "\",\"properties\":{\"wardNumber\":170,\"name\":\"Ward 170\"}}]}";
                    case "existsByUlb_IdAndNameIgnoreCaseAndIdNot",
                         "existsByUlb_IdAndWardNumberAndIdNot",
                         "existsByUlbIsNullAndWardNumberAndIdNot",
                         "existsByUlbIsNullAndNameIgnoreCaseAndIdNot" -> false;
                    case "saveAndFlush", "save" -> args[0];
                    case "countAllOfficers" -> activeOfficersCount;
                    case "countAllComplaints" -> complaintsCount;
                    case "delete" -> {
                        deletedCalled = true;
                        yield null;
                    }
                    default -> throw new UnsupportedOperationException("Unexpected call: " + method.getName());
                }
        );

        UlbRepository ulbRepo = (UlbRepository) Proxy.newProxyInstance(
                UlbRepository.class.getClassLoader(),
                new Class<?>[]{UlbRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "findByIsActiveTrueAndDistrictNameIgnoreCaseOrderByNameAsc",
                         "findByIsActiveTrueOrderByDistrictNameAscNameAsc" -> List.of(chennai);
                    case "findDistinctActiveDistrictNames" -> List.of("Chennai");
                    default -> Collections.emptyList();
                }
        );

        AdminAuditService auditStub = new AdminAuditService(null, null, null, null) {
            @Override
            public void record(String action, String entityType, UUID entityId,
                               Map<String, Object> beforeState, Map<String, Object> afterState) {
                auditActions.add(action + ":" + entityType + ":" + entityId);
            }
        };

        AdminSupport adminSupport = new AdminSupport();
        ReflectionTestUtils.setField(adminSupport, "maxPageSize", 50);
        service = new WardAdminService(
                wardRepo,
                ulbRepo,
                new WardGeoJsonMapper(),
                auditStub,
                adminSupport,
                new ObjectMapper()
        );

        mockMvc = MockMvcBuilders.standaloneSetup(
                new WardController(service),
                new PublicWardController(service),
                new AdminWardController(service),
                new AdminUlbController(service)
        ).build();
    }

    private MultiPolygon sampleRect(double minLng, double minLat, double maxLng, double maxLat) {
        Coordinate[] coords = new Coordinate[]{
                new Coordinate(minLng, minLat),
                new Coordinate(maxLng, minLat),
                new Coordinate(maxLng, maxLat),
                new Coordinate(minLng, maxLat),
                new Coordinate(minLng, minLat)
        };
        Polygon poly = GF.createPolygon(GF.createLinearRing(coords));
        MultiPolygon mp = GF.createMultiPolygon(new Polygon[]{poly});
        mp.setSRID(4326);
        return mp;
    }

    @Test
    @DisplayName("GET /api/wards/lookup handles inside, boundary edge, and outside fallback -> Ward 99")
    void lookupInsideEdgeAndOutsideFallback() throws Exception {
        // Inside polygon
        mockMvc.perform(get("/api/wards/lookup").param("lat", "13.01").param("lng", "80.25"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.wardNumber").value(170))
                .andExpect(jsonPath("$.fallback").value(false))
                .andExpect(jsonPath("$.matchedBy").value("CONTAINS"))
                .andExpect(jsonPath("$.ulb.ulbCode").value("803339"));

        // Edge of polygon
        mockMvc.perform(get("/api/wards/lookup").param("lat", "13.01").param("lng", "80.24"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.wardNumber").value(170))
                .andExpect(jsonPath("$.fallback").value(false));

        // Outside every ward -> falls back to Ward 99 Unassigned
        mockMvc.perform(get("/api/wards/lookup").param("lat", "11.00").param("lng", "79.00"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.wardNumber").value(99))
                .andExpect(jsonPath("$.fallback").value(true))
                .andExpect(jsonPath("$.protected").value(true))
                .andExpect(jsonPath("$.matchedBy").value("FALLBACK_UNASSIGNED"));
    }

    @Test
    @DisplayName("GET /api/admin/ulbs, simplified GET /api/admin/wards, and full /boundary endpoints")
    void adminUlbsSimplifiedListAndFullBoundary() throws Exception {
        mockMvc.perform(get("/api/admin/ulbs").param("district", "Chennai"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].ulbCode").value("803339"))
                .andExpect(jsonPath("$[0].districtName").value("Chennai"));

        mockMvc.perform(get("/api/admin/wards")
                        .param("ulb_id", chennai.getId().toString())
                        .param("q", "Ward")
                        .param("page", "0")
                        .param("limit", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].simplified").value(true))
                .andExpect(jsonPath("$.content[0].ulbName").value("Chennai"))
                .andExpect(jsonPath("$.content[0].boundary.type").value("MultiPolygon"));

        assertEquals(0.0001, capturedSimplifyTolerance);

        mockMvc.perform(get("/api/admin/wards/" + ward170.getId() + "/boundary"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.wardNumber").value(170))
                .andExpect(jsonPath("$.boundary.type").value("MultiPolygon"))
                .andExpect(jsonPath("$.boundary.srid").value(4326));
    }

    @Test
    @DisplayName("Activate/rename imported ward and delete checks with audit logging")
    void activateAndDeleteAuditAndProtection() throws Exception {
        mockMvc.perform(post("/api/admin/wards/" + ward170.getId() + "/activate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Adyar\",\"version\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Adyar"))
                .andExpect(jsonPath("$.active").value(true));

        assertTrue(auditActions.contains("ACTIVATE:WARD:" + ward170.getId()));

        complaintsCount = 3L;
        assertThrows(ConflictException.class, () -> service.delete(ward170.getId()));
        assertFalse(deletedCalled);

        complaintsCount = 0L;
        mockMvc.perform(delete("/api/admin/wards/" + ward170.getId()))
                .andExpect(status().isNoContent());
        assertTrue(deletedCalled);
        assertTrue(auditActions.contains("DELETE:WARD:" + ward170.getId()));
    }

    @Test
    @DisplayName("GET /api/public/wards/boundaries returns simplified GeoJSON FeatureCollection")
    void publicWardBoundariesFeatureCollection() throws Exception {
        mockMvc.perform(get("/api/public/wards/boundaries").param("ulb_code", "803339"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("FeatureCollection"))
                .andExpect(jsonPath("$.features[0].properties.wardNumber").value(170));
    }
}
