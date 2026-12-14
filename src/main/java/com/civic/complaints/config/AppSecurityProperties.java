package com.civic.complaints.config;

import jakarta.annotation.PostConstruct;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.validation.annotation.Validated;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

@Configuration
@ConfigurationProperties(prefix = "app.security")
@Validated
@Getter
@Setter
public class AppSecurityProperties {

    @Valid
    private JwtProperties jwt = new JwtProperties();

    @Valid
    private OtpProperties otp = new OtpProperties();

    @Valid
    private GoogleProperties google = new GoogleProperties();

    private final Environment environment;

    public AppSecurityProperties(Environment environment) {
        this.environment = environment;
    }

    @PostConstruct
    public void validateSecrets() {
        boolean isProd = Arrays.asList(environment.getActiveProfiles()).contains("prod");

        validateSecretValue(jwt.getSecret(), "app.security.jwt.secret", 32);
        validateSecretValue(otp.getHmacSecret(), "app.security.otp.hmac-secret", 16);

        if (isProd) {
            // Calling getProperty forces placeholder resolution and throws if ${DATABASE_PASSWORD} is unresolved
            String dsPass = environment.getProperty("spring.datasource.password");
            if (dsPass == null || dsPass.isBlank() || dsPass.contains("${")) {
                throw new IllegalStateException("spring.datasource.password must be configured in prod profile");
            }
            // Force placeholder check on JWT and OTP secrets as well
            environment.getRequiredProperty("app.security.jwt.secret");
            environment.getRequiredProperty("app.security.otp.hmac-secret");

            // Require SMTP host, username and password in prod profile
            validateRequiredProdProperty("spring.mail.host");
            validateRequiredProdProperty("spring.mail.username");
            validateRequiredProdProperty("spring.mail.password");
        }
    }

    private void validateRequiredProdProperty(String key) {
        String value = environment.getProperty(key);
        if (value == null || value.isBlank() || value.contains("${")) {
            throw new IllegalStateException(key + " must be configured in prod profile");
        }
    }

    private void validateSecretValue(String value, String propertyName, int minBytes) {
        if (value == null || value.isBlank() || value.contains("${")) {
            throw new IllegalStateException(propertyName + " must be configured (unresolved placeholder or blank)");
        }
        if (value.getBytes(StandardCharsets.UTF_8).length < minBytes) {
            throw new IllegalStateException(propertyName + " must be at least " + minBytes + " bytes");
        }
    }

    @Getter
    @Setter
    public static class JwtProperties {
        @NotBlank(message = "JWT secret must not be blank")
        private String secret;

        @Min(60000)
        private long expirationMs = 900000;

        @Min(60000)
        private long refreshExpirationMs = 604800000;
    }

    @Getter
    @Setter
    public static class OtpProperties {
        @NotBlank(message = "OTP HMAC secret must not be blank")
        private String hmacSecret;

        @Min(1)
        private int validityMinutes = 5;

        @Min(1)
        private int maxAttempts = 3;
    }

    @Getter
    @Setter
    public static class GoogleProperties {
        private String clientId = "";
        private String certsUrl = "https://www.googleapis.com/oauth2/v3/certs";
        private int connectTimeoutMs = 4000;
        private int readTimeoutMs = 4000;
    }
}
