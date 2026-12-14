package com.civic.complaints.security;

import com.civic.complaints.config.AppMailConfig;
import com.civic.complaints.config.AppMailProperties;
import com.civic.complaints.config.AppSecurityProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import static org.junit.jupiter.api.Assertions.assertThrows;

class ProdProfileSecretsTest {

    @Configuration
    @EnableAutoConfiguration(exclude = {
            DataSourceAutoConfiguration.class,
            HibernateJpaAutoConfiguration.class,
            FlywayAutoConfiguration.class
    })
    @Import({AppSecurityProperties.class, AppMailProperties.class, AppMailConfig.class})
    static class TestProdConfig {
    }

    @Test
    @DisplayName("Prod profile refuses to start when JWT_SECRET is missing")
    void prodProfileRefusesToStartWithoutJwtSecret() {
        assertThrows(Exception.class, () -> {
            try (ConfigurableApplicationContext ignored = new SpringApplicationBuilder(TestProdConfig.class)
                    .web(WebApplicationType.NONE)
                    .profiles("prod")
                    .properties(
                            "DATABASE_URL=jdbc:postgresql://localhost:5432/complaints_db",
                            "DATABASE_USERNAME=postgres",
                            "DATABASE_PASSWORD=strong_prod_password",
                            "OTP_HMAC_SECRET=strong_otp_secret_key",
                            "MAIL_HOST=smtp.gmail.com",
                            "MAIL_USERNAME=mailer",
                            "MAIL_PASSWORD=mailpass"
                    )
                    .run()) {
                // Must fail before context starts
            }
        });
    }

    @Test
    @DisplayName("Prod profile refuses to start when OTP_HMAC_SECRET is missing")
    void prodProfileRefusesToStartWithoutOtpSecret() {
        assertThrows(Exception.class, () -> {
            try (ConfigurableApplicationContext ignored = new SpringApplicationBuilder(TestProdConfig.class)
                    .web(WebApplicationType.NONE)
                    .profiles("prod")
                    .properties(
                            "DATABASE_URL=jdbc:postgresql://localhost:5432/complaints_db",
                            "DATABASE_USERNAME=postgres",
                            "DATABASE_PASSWORD=strong_prod_password",
                            "JWT_SECRET=404E635266556A586E3272357538782F413F4428472B4B6250645367566B5970",
                            "MAIL_HOST=smtp.gmail.com",
                            "MAIL_USERNAME=mailer",
                            "MAIL_PASSWORD=mailpass"
                    )
                    .run()) {
                // Must fail before context starts
            }
        });
    }

    @Test
    @DisplayName("Prod profile refuses to start when DATABASE_PASSWORD is missing or blank")
    void prodProfileRefusesToStartWithoutDbPassword() {
        assertThrows(Exception.class, () -> {
            try (ConfigurableApplicationContext ignored = new SpringApplicationBuilder(TestProdConfig.class)
                    .web(WebApplicationType.NONE)
                    .profiles("prod")
                    .properties(
                            "DATABASE_URL=jdbc:postgresql://localhost:5432/complaints_db",
                            "DATABASE_USERNAME=postgres",
                            "JWT_SECRET=404E635266556A586E3272357538782F413F4428472B4B6250645367566B5970",
                            "OTP_HMAC_SECRET=strong_otp_secret_key",
                            "MAIL_HOST=smtp.gmail.com",
                            "MAIL_USERNAME=mailer",
                            "MAIL_PASSWORD=mailpass"
                    )
                    .run()) {
                // Must fail before context starts
            }
        });
    }

    @Test
    @DisplayName("Prod profile refuses to start when MAIL_USERNAME is missing")
    void prodProfileRefusesToStartWithoutMailUsername() {
        assertThrows(Exception.class, () -> {
            try (ConfigurableApplicationContext ignored = new SpringApplicationBuilder(TestProdConfig.class)
                    .web(WebApplicationType.NONE)
                    .profiles("prod")
                    .properties(
                            "DATABASE_URL=jdbc:postgresql://localhost:5432/complaints_db",
                            "DATABASE_USERNAME=postgres",
                            "DATABASE_PASSWORD=strong_prod_password",
                            "JWT_SECRET=404E635266556A586E3272357538782F413F4428472B4B6250645367566B5970",
                            "OTP_HMAC_SECRET=strong_otp_secret_key",
                            "MAIL_HOST=smtp.gmail.com",
                            "MAIL_PASSWORD=mailpass"
                    )
                    .run()) {
                // Must fail before context starts
            }
        });
    }

    @Test
    @DisplayName("Prod profile refuses to start when MAIL_PASSWORD is missing")
    void prodProfileRefusesToStartWithoutMailPassword() {
        assertThrows(Exception.class, () -> {
            try (ConfigurableApplicationContext ignored = new SpringApplicationBuilder(TestProdConfig.class)
                    .web(WebApplicationType.NONE)
                    .profiles("prod")
                    .properties(
                            "DATABASE_URL=jdbc:postgresql://localhost:5432/complaints_db",
                            "DATABASE_USERNAME=postgres",
                            "DATABASE_PASSWORD=strong_prod_password",
                            "JWT_SECRET=404E635266556A586E3272357538782F413F4428472B4B6250645367566B5970",
                            "OTP_HMAC_SECRET=strong_otp_secret_key",
                            "MAIL_HOST=smtp.gmail.com",
                            "MAIL_USERNAME=mailer"
                    )
                    .run()) {
                // Must fail before context starts
            }
        });
    }

    @Test
    @DisplayName("Prod profile refuses to start when app.mail.redirect-to is set")
    void prodProfileRefusesToStartWithMailRedirectSet() {
        assertThrows(Exception.class, () -> {
            try (ConfigurableApplicationContext ignored = new SpringApplicationBuilder(TestProdConfig.class)
                    .web(WebApplicationType.NONE)
                    .profiles("prod")
                    .properties(
                            "DATABASE_URL=jdbc:postgresql://localhost:5432/complaints_db",
                            "DATABASE_USERNAME=postgres",
                            "DATABASE_PASSWORD=strong_prod_password",
                            "JWT_SECRET=404E635266556A586E3272357538782F413F4428472B4B6250645367566B5970",
                            "OTP_HMAC_SECRET=strong_otp_secret_key",
                            "MAIL_HOST=smtp.gmail.com",
                            "MAIL_USERNAME=mailer",
                            "MAIL_PASSWORD=mailpass",
                            "MAIL_REDIRECT_TO=sink@civic-qa.in"
                    )
                    .run()) {
                // Must fail before context starts
            }
        });
    }
}
