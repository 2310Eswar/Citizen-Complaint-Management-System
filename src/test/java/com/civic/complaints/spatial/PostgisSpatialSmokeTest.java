package com.civic.complaints.spatial;

import com.civic.complaints.repository.WardRepository;
import com.civic.complaints.service.complaint.GeoValidationService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@Testcontainers
class PostgisSpatialSmokeTest {

    @Container
    static PostgreSQLContainer<?> postgisContainer = new PostgreSQLContainer<>(
            DockerImageName.parse("postgis/postgis:16-3.4").asCompatibleSubstituteFor("postgres")
    );

    @org.springframework.test.context.DynamicPropertySource
    static void configureProperties(org.springframework.test.context.DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgisContainer::getJdbcUrl);
        registry.add("spring.datasource.username", postgisContainer::getUsername);
        registry.add("spring.datasource.password", postgisContainer::getPassword);
    }

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private GeoValidationService geoValidationService;

    @Autowired
    private WardRepository wardRepository;

    @Test
    @DisplayName("Verify PostGIS extension and spatial tables are active")
    void testPostgisExtensionPresent() {
        String version = jdbcTemplate.queryForObject("SELECT PostGIS_Full_Version()", String.class);
        assertNotNull(version);
        assertTrue(version.contains("POSTGIS="), "PostGIS extension must be installed and active");
    }

    @Test
    @DisplayName("Verify ST_Covers on sample ward: inside, outside, and boundary edge")
    void testStCoversBoundaryBehavior() {
        // Ward 1 (Central Business Ward): POLYGON((80.2500 13.0600, 80.2900 13.0600, 80.2900 13.1000, 80.2500 13.1000, 80.2500 13.0600))
        jdbcTemplate.execute("""
                INSERT INTO wards (id, ward_number, name, boundary, area_sq_km) VALUES (
                    'f1000000-0000-0000-0000-000000000001',
                    1,
                    'Central Business Ward (Test)',
                    ST_Multi(ST_GeomFromText('POLYGON((80.2500 13.0600, 80.2900 13.0600, 80.2900 13.1000, 80.2500 13.1000, 80.2500 13.0600))', 4326)),
                    12.50
                ) ON CONFLICT DO NOTHING
                """);

        // 1. Point strictly inside Ward 1 (80.2700, 13.0800)
        String insideSql = """
            SELECT ward_number FROM wards
            WHERE ST_Covers(boundary, ST_SetSRID(ST_MakePoint(80.2700, 13.0800), 4326))
            LIMIT 1
            """;
        Integer insideWard = jdbcTemplate.queryForObject(insideSql, Integer.class);
        assertEquals(1, insideWard, "Point strictly inside should match Ward 1");

        // 2. Point outside all sample wards (80.1000, 13.0000)
        String outsideSql = """
            SELECT ward_number FROM wards
            WHERE ST_Covers(boundary, ST_SetSRID(ST_MakePoint(80.1000, 13.0000), 4326))
            """;
        List<Integer> outsideWards = jdbcTemplate.queryForList(outsideSql, Integer.class);
        assertTrue(outsideWards.isEmpty(), "Point far outside all wards should match nothing");

        // 3. Point EXACTLY on the boundary edge between lon 80.2500 and lat 13.0800 (western boundary edge of Ward 1)
        // ST_Covers includes boundary points, whereas ST_Contains excludes them!
        String boundarySql = """
            SELECT ward_number FROM wards
            WHERE ST_Covers(boundary, ST_SetSRID(ST_MakePoint(80.2500, 13.0800), 4326))
            LIMIT 1
            """;
        Integer boundaryWard = jdbcTemplate.queryForObject(boundarySql, Integer.class);
        assertEquals(1, boundaryWard, "Point exactly on boundary edge must be covered by Ward 1 under ST_Covers");
    }

    @Test
    @DisplayName("Verify ST_DWithin duplicate detection on geography: 49m matches, 51m does not")
    void testStDWithinDuplicateDetection() {
        // Reference point: Chennai Central (80.275000, 13.082700)
        double originLon = 80.275000;
        double originLat = 13.082700;

        // 1 degree latitude ~ 111,139 meters => 1 meter ~ 0.000008997 degrees latitude
        // 49 meters offset north ~ 49 * 0.000008997 = +0.000440853 degrees lat
        // 51 meters offset north ~ 51 * 0.000008997 = +0.000458847 degrees lat

        String testDistancesSql = """
            SELECT
                ST_DWithin(
                    ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography,
                    ST_SetSRID(ST_MakePoint(?, ? + 0.000440853), 4326)::geography,
                    50.0
                ) AS within_49m,
                ST_DWithin(
                    ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography,
                    ST_SetSRID(ST_MakePoint(?, ? + 0.000458847), 4326)::geography,
                    50.0
                ) AS within_51m,
                ST_Distance(
                    ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography,
                    ST_SetSRID(ST_MakePoint(?, ? + 0.000440853), 4326)::geography
                ) AS exact_dist_49,
                ST_Distance(
                    ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography,
                    ST_SetSRID(ST_MakePoint(?, ? + 0.000458847), 4326)::geography
                ) AS exact_dist_51
            """;

        Map<String, Object> result = jdbcTemplate.queryForMap(
                testDistancesSql,
                originLon, originLat, originLon, originLat,
                originLon, originLat, originLon, originLat,
                originLon, originLat, originLon, originLat,
                originLon, originLat, originLon, originLat
        );

        Boolean within49m = (Boolean) result.get("within_49m");
        Boolean within51m = (Boolean) result.get("within_51m");
        Double dist49 = ((Number) result.get("exact_dist_49")).doubleValue();
        Double dist51 = ((Number) result.get("exact_dist_51")).doubleValue();

        assertTrue(dist49 < 50.0, "Point 49m should measure strictly under 50.0m (actual: " + dist49 + "m)");
        assertTrue(dist51 > 50.0, "Point 51m should measure strictly over 50.0m (actual: " + dist51 + "m)");
        assertTrue(within49m, "ST_DWithin at 49m must return true");
        assertFalse(within51m, "ST_DWithin at 51m must return false");
    }

    @Test
    @DisplayName("Coimbatore coordinate passes service-area validation and resolves to a Coimbatore ward")
    void testCoimbatorePointResolvesToCoimbatoreWard() {
        jdbcTemplate.execute("""
                INSERT INTO wards (id, ward_number, name, boundary, area_sq_km) VALUES (
                    'f2000000-0000-0000-0000-000000000101',
                    101,
                    'SAMPLE Coimbatore - RS Puram',
                    ST_Multi(ST_GeomFromText('POLYGON((76.9200 10.9900, 76.9600 10.9900, 76.9600 11.0300, 76.9200 11.0300, 76.9200 10.9900))', 4326)),
                    19.40
                ) ON CONFLICT DO NOTHING
                """);
        double lat = 11.0168;
        double lng = 76.9558;
        assertDoesNotThrow(() -> geoValidationService.validateCoordinates(lat, lng));
        var ward = wardRepository.findActiveWardByPoint(lng, lat)
                .orElseThrow(() -> new AssertionError("Expected Coimbatore coordinate to match a seeded Coimbatore ward"));
        assertEquals(101, ward.getWardNumber());
        assertTrue(ward.getName().contains("Coimbatore"), "Matched ward should be a Coimbatore ward, got: " + ward.getName());
    }
}
