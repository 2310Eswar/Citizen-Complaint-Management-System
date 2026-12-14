package com.civic.complaints.controller;

import com.civic.complaints.config.AppAiProperties;
import com.civic.complaints.dto.ai.AiDtos.DescribeAssistRequest;
import com.civic.complaints.dto.ai.AiDtos.DescribeAssistResponse;
import com.civic.complaints.security.RateLimitService;
import com.civic.complaints.security.UserPrincipal;
import com.civic.complaints.service.admin.AdminSupport;
import com.civic.complaints.service.ai.GeminiAssistService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Duration;

@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
@Tag(name = "AI Assistant", description = "Authenticated server-side Gemini assistant for issue description drafting")
public class AiAssistController {

    private final GeminiAssistService geminiAssistService;
    private final RateLimitService rateLimitService;
    private final AdminSupport adminSupport;
    private final AppAiProperties appAiProperties;

    @PostMapping("/describe-assist")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Generate or refine a factual municipal issue description via Gemini (JSON)")
    public DescribeAssistResponse describeAssist(
            @Valid @RequestBody DescribeAssistRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {
        enforceRateLimit(principal);
        return geminiAssistService.assist(request);
    }

    @PostMapping(value = "/describe-assist/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Stream AI issue description assistance over Server-Sent Events (SSE)")
    public SseEmitter describeAssistStream(
            @Valid @RequestBody DescribeAssistRequest request,
            @AuthenticationPrincipal UserPrincipal principal,
            HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-cache, no-transform");
        response.setHeader("X-Accel-Buffering", "no");
        enforceRateLimit(principal);
        return geminiAssistService.assistStream(request);
    }

    private void enforceRateLimit(UserPrincipal principal) {
        int limitPerMin = Math.max(1, appAiProperties.getRateLimitPerMin());
        String ip = adminSupport.resolveClientIp();
        rateLimitService.checkWindowLimit(
                "ai:user:" + principal.getId(),
                limitPerMin,
                Duration.ofMinutes(1),
                "You have reached the AI assistant limit (" + limitPerMin + " requests/min). Please wait a moment and try again.");
        rateLimitService.checkWindowLimit(
                "ai:ip:" + ip,
                limitPerMin * 3,
                Duration.ofMinutes(1),
                "Too many AI assistant requests from this network. Please wait a moment.");
    }
}
