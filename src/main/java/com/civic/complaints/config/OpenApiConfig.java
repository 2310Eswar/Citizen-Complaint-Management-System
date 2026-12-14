package com.civic.complaints.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI civicOpenApi() {
        final String bearerSchemeName = "bearerAuth";
        return new OpenAPI()
                .info(new Info()
                        .title("Citizen Complaint Reporting System API")
                        .version("1.0.0")
                        .description("""
                                Civic Grievance Platform with PostGIS Geo-Tagging, Precision SLA Timers, and 4-Level Automatic Department Escalation.
                                
                                Account Lockout Policy: Accounts are temporarily locked for 15 minutes after 5 consecutive failed login attempts.
                                Rate Limits: Login (10/min), Register (5/min), OTP Verify (10/min), OTP Resend & Forgot Password (5/min).
                                """)
                        .contact(new Contact().name("Civic Engineering Team").email("admin@civic.gov")))
                .addSecurityItem(new SecurityRequirement().addList(bearerSchemeName))
                .components(new Components()
                        .addSecuritySchemes(bearerSchemeName,
                                new SecurityScheme()
                                        .name(bearerSchemeName)
                                        .type(SecurityScheme.Type.HTTP)
                                        .scheme("bearer")
                                        .bearerFormat("JWT")));
    }
}
