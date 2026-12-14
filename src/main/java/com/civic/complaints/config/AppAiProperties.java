package com.civic.complaints.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConfigurationProperties(prefix = "app.ai")
@Getter
@Setter
public class AppAiProperties {

    private String provider = "aistudio";
    private String geminiApiKey = "";
    private String geminiModel = "gemini-2.5-flash";
    private String baseUrl = "";
    private int rateLimitPerMin = 10;
    private int connectTimeoutMs = 5000;
    private int readTimeoutMs = 20000;
}
