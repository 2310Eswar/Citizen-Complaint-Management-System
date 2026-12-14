package com.civic.complaints.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/**
 * Ensures every API response carries an authoritative RFC-1123 HTTP Date header
 * driven by the injected java.time.Clock so frontend SLA countdown rings can correct client drift.
 */
@Component
@RequiredArgsConstructor
public class ServerTimeHeaderFilter extends OncePerRequestFilter {

    private final Clock clock;

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (request.getRequestURI() != null && request.getRequestURI().startsWith("/api/")) {
            response.setHeader(HttpHeaders.DATE,
                    DateTimeFormatter.RFC_1123_DATE_TIME.withZone(ZoneOffset.UTC).format(clock.instant()));
        }
        filterChain.doFilter(request, response);
    }
}
