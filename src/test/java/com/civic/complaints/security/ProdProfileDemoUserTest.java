package com.civic.complaints.security;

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

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest
@ActiveProfiles("prod")
@Testcontainers
class ProdProfileDemoUserTest {

    @Container
    static PostgreSQLContainer<?> postgisContainer = new PostgreSQLContainer<>(
            DockerImageName.parse("postgis/postgis:16-3.4").asCompatibleSubstituteFor("postgres")
    );

    @org.springframework.test.context.DynamicPropertySource
    static void configureProperties(org.springframework.test.context.DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgisContainer::getJdbcUrl);
        registry.add("spring.datasource.username", postgisContainer::getUsername);
        registry.add("spring.datasource.password", postgisContainer::getPassword);
        // Supply required production secrets so application boots under prod profile
        registry.add("JWT_SECRET", () -> "404E635266556A586E3272357538782F413F4428472B4B6250645367566B5970");
        registry.add("OTP_HMAC_SECRET", () -> "c2VjdXJlX290cF9obWFjX3NoYTI1Nl9zZWNyZXRfa2V5XzIwMjY=");
        registry.add("DATABASE_PASSWORD", postgisContainer::getPassword);
        registry.add("DATABASE_URL", postgisContainer::getJdbcUrl);
        registry.add("DATABASE_USERNAME", postgisContainer::getUsername);
        registry.add("MAIL_HOST", () -> "localhost");
        registry.add("MAIL_USERNAME", () -> "test");
        registry.add("MAIL_PASSWORD", () -> "test");
        registry.add("SUPER_ADMIN_EMAIL", () -> "prod.bootstrap.admin@civic.gov");
        registry.add("SUPER_ADMIN_INITIAL_PASSWORD", () -> "ProdBootstrapStrong#2026");
    }

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    @DisplayName("Verify that prod profile has zero demo users/wards and bootstraps exactly one super admin with must_change_password=true")
    void testProdProfileHasZeroDemoUsersAndZeroSampleWards() {
        Integer nonAdminUserCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM users WHERE role <> 'ADMIN'", Integer.class);
        Integer adminCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM users WHERE role = 'ADMIN'", Integer.class);
        Boolean adminMustChange = jdbcTemplate.queryForObject(
                "SELECT must_change_password FROM users WHERE role = 'ADMIN'", Boolean.class);
        Integer wardCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM wards WHERE is_protected = false", Integer.class);
        Integer protectedWardCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM wards WHERE ward_number = 99 AND is_protected = true", Integer.class);
        Integer departmentCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM departments", Integer.class);
        Integer categoryCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM categories", Integer.class);
        Integer slaCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM sla_policies", Integer.class);

        assertEquals(0, nonAdminUserCount, "Production baseline must contain 0 demo citizens or officers");
        assertEquals(1, adminCount, "Production bootstrap must create exactly one super admin");
        assertEquals(Boolean.TRUE, adminMustChange, "Bootstrapped super admin must require password change on first login");
        assertEquals(0, wardCount, "Production baseline must contain 0 sample municipal wards");
        assertEquals(1, protectedWardCount, "Production baseline must contain protected Ward 99 (Unassigned)");
        assertEquals(5, departmentCount, "Production baseline must contain 5 official departments");
        assertEquals(5, categoryCount, "Production baseline must contain 5 official categories");
        assertEquals(20, slaCount, "Production baseline must contain all 20 standard SLA policies");
    }
}
