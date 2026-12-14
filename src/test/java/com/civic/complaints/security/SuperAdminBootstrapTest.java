package com.civic.complaints.security;

import com.civic.complaints.CitizenComplaintApplication;
import com.civic.complaints.config.SuperAdminBootstrapRunner;
import com.civic.complaints.entity.Role;
import com.civic.complaints.entity.User;
import com.civic.complaints.repository.UserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class SuperAdminBootstrapTest {

    @Container
    static PostgreSQLContainer<?> postgis = new PostgreSQLContainer<>(
            DockerImageName.parse("postgis/postgis:16-3.4").asCompatibleSubstituteFor("postgres")
    );

    @Test
    @DisplayName("Prod refuses to start without SUPER_ADMIN env vars when no ADMIN exists; creates once idempotently and never logs password")
    void prodBootstrapLifecycleAndSecretProtection(CapturedOutput output) {
        String bootstrapEmail = "root.superadmin@civic-qa.in";
        String initialPassword = "SuperSecretInitPass#2026";

        // 1. No ADMIN exists and SUPER_ADMIN_* omitted -> prod refuses to start
        assertThrows(Exception.class, () -> {
            try (ConfigurableApplicationContext ignored = new SpringApplicationBuilder(CitizenComplaintApplication.class)
                    .web(WebApplicationType.NONE)
                    .profiles("prod")
                    .properties(
                            "spring.datasource.url=" + postgis.getJdbcUrl(),
                            "spring.datasource.username=" + postgis.getUsername(),
                            "spring.datasource.password=" + postgis.getPassword(),
                            "DATABASE_URL=" + postgis.getJdbcUrl(),
                            "DATABASE_USERNAME=" + postgis.getUsername(),
                            "DATABASE_PASSWORD=" + postgis.getPassword(),
                            "JWT_SECRET=404E635266556A586E3272357538782F413F4428472B4B6250645367566B5970",
                            "OTP_HMAC_SECRET=c2VjdXJlX290cF9obWFjX3NoYTI1Nl9zZWNyZXRfa2V5XzIwMjY=",
                            "MAIL_HOST=localhost",
                            "MAIL_USERNAME=prod_mailer",
                            "MAIL_PASSWORD=prod_mail_pass"
                    )
                    .run()) {
                // Must fail before becoming ready
            }
        });

        // 2. Supplying SUPER_ADMIN_* creates exactly one ADMIN with mustChangePassword=true
        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(CitizenComplaintApplication.class)
                .web(WebApplicationType.NONE)
                .profiles("prod")
                .properties(
                        "spring.datasource.url=" + postgis.getJdbcUrl(),
                        "spring.datasource.username=" + postgis.getUsername(),
                        "spring.datasource.password=" + postgis.getPassword(),
                        "DATABASE_URL=" + postgis.getJdbcUrl(),
                        "DATABASE_USERNAME=" + postgis.getUsername(),
                        "DATABASE_PASSWORD=" + postgis.getPassword(),
                        "JWT_SECRET=404E635266556A586E3272357538782F413F4428472B4B6250645367566B5970",
                        "OTP_HMAC_SECRET=c2VjdXJlX290cF9obWFjX3NoYTI1Nl9zZWNyZXRfa2V5XzIwMjY=",
                        "MAIL_HOST=localhost",
                        "MAIL_USERNAME=prod_mailer",
                        "MAIL_PASSWORD=prod_mail_pass",
                        "SUPER_ADMIN_EMAIL=" + bootstrapEmail,
                        "SUPER_ADMIN_INITIAL_PASSWORD=" + initialPassword
                )
                .run()) {
            UserRepository userRepository = ctx.getBean(UserRepository.class);
            SuperAdminBootstrapRunner runner = ctx.getBean(SuperAdminBootstrapRunner.class);

            assertEquals(1L, userRepository.countByRole(Role.ADMIN));
            User admin = userRepository.findFirstByRole(Role.ADMIN).orElseThrow();
            assertEquals(bootstrapEmail, admin.getEmail());
            assertTrue(admin.isMustChangePassword());

            // Calling bootstrap again is idempotent and does not create a second admin
            runner.bootstrapIfNeeded();
            assertEquals(1L, userRepository.countByRole(Role.ADMIN));
        }

        // 3. Subsequent startup WITHOUT SUPER_ADMIN_* succeeds because ADMIN already exists (and ignores bootstrap env vars)
        try (ConfigurableApplicationContext ctx2 = new SpringApplicationBuilder(CitizenComplaintApplication.class)
                .web(WebApplicationType.NONE)
                .profiles("prod")
                .properties(
                        "spring.datasource.url=" + postgis.getJdbcUrl(),
                        "spring.datasource.username=" + postgis.getUsername(),
                        "spring.datasource.password=" + postgis.getPassword(),
                        "DATABASE_URL=" + postgis.getJdbcUrl(),
                        "DATABASE_USERNAME=" + postgis.getUsername(),
                        "DATABASE_PASSWORD=" + postgis.getPassword(),
                        "JWT_SECRET=404E635266556A586E3272357538782F413F4428472B4B6250645367566B5970",
                        "OTP_HMAC_SECRET=c2VjdXJlX290cF9obWFjX3NoYTI1Nl9zZWNyZXRfa2V5XzIwMjY=",
                        "MAIL_HOST=localhost",
                        "MAIL_USERNAME=prod_mailer",
                        "MAIL_PASSWORD=prod_mail_pass",
                        "SUPER_ADMIN_EMAIL=ignored.second@civic-qa.in",
                        "SUPER_ADMIN_INITIAL_PASSWORD=IgnoredSecondPass#2026"
                )
                .run()) {
            UserRepository userRepository = ctx2.getBean(UserRepository.class);
            assertEquals(1L, userRepository.countByRole(Role.ADMIN));
            assertEquals(bootstrapEmail, userRepository.findFirstByRole(Role.ADMIN).orElseThrow().getEmail());
        }

        String logs = output.getAll();
        assertFalse(logs.contains(initialPassword), "Initial super admin password must NEVER appear in logs");
        assertFalse(logs.contains("IgnoredSecondPass#2026"), "Bootstrap password must NEVER appear in logs");
        assertFalse(logs.contains(bootstrapEmail), "Raw super admin email should not be logged unmasked");
    }
}
