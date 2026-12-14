package com.civic.complaints.controller;

import com.civic.complaints.dto.auth.GenericMessageResponse;
import com.civic.complaints.dto.auth.UserProfileDto;
import com.civic.complaints.dto.auth.UserProfileDtos.*;
import com.civic.complaints.security.RateLimitService;
import com.civic.complaints.security.RefreshTokenService;
import com.civic.complaints.security.UserPrincipal;
import com.civic.complaints.service.AuthService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/users")
@RequiredArgsConstructor
@Tag(name = "Users", description = "Authenticated user profile, OTP contact change, and session endpoints")
public class UserController {

    private static final String REFRESH_COOKIE_NAME = "refresh_token";

    private final AuthService authService;
    private final RefreshTokenService refreshTokenService;
    private final RateLimitService rateLimitService;

    @GetMapping("/me")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Get current authenticated user's profile and role/officer metadata")
    public ResponseEntity<UserProfileDto> getCurrentUser(@AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(authService.getCurrentUserProfile(principal.getId()));
    }

    @GetMapping("/me/profile")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Get current user's editable profile and notification preferences")
    public ResponseEntity<UserProfileDto> getProfile(@AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(authService.getCurrentUserProfile(principal.getId()));
    }

    @PatchMapping("/me/profile")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Update current user's name, preferred language, and notification preferences")
    public ResponseEntity<UserProfileDto> updateProfile(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody UpdateProfileRequest request) {
        return ResponseEntity.ok(authService.updateProfile(principal.getId(), request));
    }

    @PostMapping("/me/contact-change/request")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Request OTP verification for changing email or mobile number (rate-limited, generic response)")
    public ResponseEntity<GenericMessageResponse> requestContactChange(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody RequestContactChangeRequest request,
            HttpServletRequest httpRequest) {
        String ip = extractClientIp(httpRequest);
        rateLimitService.checkWindowLimit("contact-change:req:user:" + principal.getId(), 5, Duration.ofMinutes(5),
                "Too many contact change requests. Please wait before trying again.");
        rateLimitService.checkWindowLimit("contact-change:req:ip:" + ip, 10, Duration.ofMinutes(5),
                "Too many contact change requests from this network.");
        return ResponseEntity.accepted().body(authService.requestContactChange(principal.getId(), request));
    }

    @PostMapping("/me/contact-change/verify")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Verify OTP and apply email or mobile change on current user profile")
    public ResponseEntity<UserProfileDto> verifyContactChange(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody VerifyContactChangeRequest request,
            HttpServletRequest httpRequest) {
        String ip = extractClientIp(httpRequest);
        rateLimitService.checkWindowLimit("contact-change:verify:user:" + principal.getId(), 10, Duration.ofMinutes(5),
                "Too many OTP verification attempts.");
        rateLimitService.checkWindowLimit("contact-change:verify:ip:" + ip, 20, Duration.ofMinutes(5),
                "Too many OTP verification attempts from this network.");
        return ResponseEntity.ok(authService.verifyContactChange(principal.getId(), request));
    }

    @GetMapping("/me/sessions")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "List active refresh sessions for the current user (no secret tokens exposed)")
    public ResponseEntity<List<UserSessionDto>> listSessions(
            @AuthenticationPrincipal UserPrincipal principal,
            HttpServletRequest httpRequest) {
        return ResponseEntity.ok(refreshTokenService.listActiveSessions(principal.getId(), extractRefreshCookie(httpRequest)));
    }

    @PostMapping("/me/sessions/revoke-others")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Revoke all other active sessions for the current user while preserving the current cookie session")
    public ResponseEntity<Map<String, Object>> revokeOtherSessions(
            @AuthenticationPrincipal UserPrincipal principal,
            HttpServletRequest httpRequest) {
        int revoked = refreshTokenService.revokeOtherSessions(principal.getId(), extractRefreshCookie(httpRequest));
        return ResponseEntity.ok(Map.of(
                "message", "Other sessions revoked.",
                "revokedCount", revoked
        ));
    }

    private String extractRefreshCookie(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) return null;
        for (Cookie cookie : cookies) {
            if (REFRESH_COOKIE_NAME.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }

    private String extractClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
