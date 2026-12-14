package com.civic.complaints.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;

@Configuration
@ConfigurationProperties(prefix = "app.mail")
@Getter
@Setter
public class AppMailProperties {

    private String from = "noreply@civic.gov";
    private String fromName = "CivicDesk Municipal Portal";
    private String redirectTo = "";
    private boolean redirectEnabled = false;
    private String testTo = "";
    private int dailyCap = 400;
    private int recipientHourlyCap = 10;
    private int retryMaxAttempts = 3;
    private long retryBaseDelayMs = 1000L;
    private boolean consoleOtpLogging = false;
    private boolean skipReservedDomains = true;
    private List<String> skipDomains = new ArrayList<>(List.of(
            "example.com",
            "example.org",
            "example.net",
            ".invalid",
            ".test",
            ".localhost",
            "civic.gov",
            "demo.com"
    ));
}
