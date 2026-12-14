package com.civic.complaints.controller;

import com.civic.complaints.config.AppSecurityProperties;
import com.civic.complaints.dto.auth.*;
import com.civic.complaints.security.RateLimitService;
import com.civic.complaints.security.UserPrincipal;
import com.civic.complaints.service.AuthService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Arrays;
import java.util.List;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
@Tag(name = "Authentication", description = "Citizen OTP signup, JWT login, HttpOnly cookie refresh rotation, and password management")
public class AuthController {

    private static final String REFRESH_COOKIE_NAME = "refresh_token";

    private final AuthService authService;
    private final RateLimitService rateLimitService;
    private final AppSecurityProperties securityProperties;
    private final Environment environment;

    @Value("${app.cors.allowed-origins:http://localhost:5173}")
    private String allowedOrigins;

    @PostMapping("/register")
    @Operation(summary = "Register a new citizen account with email or mobile and send OTP")
    public ResponseEntity<GenericMessageResponse> register(@Valid @RequestBody RegisterRequest request,
                                                           HttpServletRequest httpRequest) {
        String idKey = (request.getEmail() != null && !request.getEmail().isBlank())
                ? request.getEmail() : request.getMobile();
        rateLimitService.checkLimit("register", extractClientIp(httpRequest), idKey, 5);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(authService.register(request));
    }

    @PostMapping("/verify-otp")
    @Operation(summary = "Verify 6-digit OTP for signup activation or password reset")
    public ResponseEntity<GenericMessageResponse> verifyOtp(@Valid @RequestBody VerifyOtpRequest request,
                                                            HttpServletRequest httpRequest) {
        rateLimitService.checkLimit("otp-verify", extractClientIp(httpRequest), request.getIdentifier(), 10);
        return ResponseEntity.ok(authService.verifyOtp(request));
    }

    @PostMapping("/resend-otp")
    @Operation(summary = "Resend OTP with 60-second cooldown")
    public ResponseEntity<GenericMessageResponse> resendOtp(@Valid @RequestBody ResendOtpRequest request,
                                                            HttpServletRequest httpRequest) {
        rateLimitService.checkLimit("otp-resend", extractClientIp(httpRequest), request.getIdentifier(), 5);
        return ResponseEntity.ok(authService.resendOtp(request));
    }

    @PostMapping("/login")
    @Operation(summary = "Authenticate with email/mobile and password; issues JWT and sets HttpOnly refresh cookie")
    public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request,
                                              HttpServletRequest httpRequest,
                                              HttpServletResponse httpResponse) {
        rateLimitService.checkLimit("login", extractClientIp(httpRequest), request.getIdentifier(), 10);
        AuthService.AuthResult result = authService.login(request);
        setRefreshCookie(httpResponse, result.rawRefreshToken(), securityProperties.getJwt().getRefreshExpirationMs() / 1000L);
        return ResponseEntity.ok(result.response());
    }

    @PostMapping("/google")
    @Operation(summary = "Sign in or register a citizen account with a verified Google Identity Services ID token")
    public ResponseEntity<AuthResponse> googleLogin(@Valid @RequestBody GoogleAuthRequest request,
                                                    HttpServletRequest httpRequest,
                                                    HttpServletResponse httpResponse) {
        rateLimitService.checkLimit("google-login", extractClientIp(httpRequest), "google", 15);
        AuthService.AuthResult result = authService.loginWithGoogle(request);
        setRefreshCookie(httpResponse, result.rawRefreshToken(), securityProperties.getJwt().getRefreshExpirationMs() / 1000L);
        return ResponseEntity.ok(result.response());
    }

    @PostMapping("/refresh")
    @Operation(summary = "Rotate refresh token cookie and issue a fresh JWT access token")
    public ResponseEntity<AuthResponse> refresh(HttpServletRequest httpRequest,
                                                HttpServletResponse httpResponse) {
        validateCsrfForCookieEndpoint(httpRequest);
        String rawRefreshToken = extractRefreshCookie(httpRequest);
        AuthService.AuthResult result = authService.refresh(rawRefreshToken);
        setRefreshCookie(httpResponse, result.rawRefreshToken(), securityProperties.getJwt().getRefreshExpirationMs() / 1000L);
        return ResponseEntity.ok(result.response());
    }

    @PostMapping("/logout")
    @Operation(summary = "Revoke refresh token family and clear HttpOnly refresh cookie")
    public ResponseEntity<GenericMessageResponse> logout(HttpServletRequest httpRequest,
                                                         HttpServletResponse httpResponse) {
        validateCsrfForCookieEndpoint(httpRequest);
        String rawRefreshToken = extractRefreshCookie(httpRequest);
        authService.logout(rawRefreshToken);
        setRefreshCookie(httpResponse, "", 0L);
        return ResponseEntity.ok(new GenericMessageResponse("Logged out successfully."));
    }

    @PostMapping("/forgot-password")
    @Operation(summary = "Request an OTP to reset forgotten password")
    public ResponseEntity<GenericMessageResponse> forgotPassword(@Valid @RequestBody ForgotPasswordRequest request,
                                                                 HttpServletRequest httpRequest) {
        rateLimitService.checkLimit("forgot-password", extractClientIp(httpRequest), request.getIdentifier(), 5);
        return ResponseEntity.ok(authService.forgotPassword(request));
    }

    @PostMapping("/reset-password")
    @Operation(summary = "Verify OTP and set a new password")
    public ResponseEntity<GenericMessageResponse> resetPassword(@Valid @RequestBody ResetPasswordRequest request,
                                                                HttpServletRequest httpRequest) {
        rateLimitService.checkLimit("reset-password", extractClientIp(httpRequest), request.getIdentifier(), 10);
        return ResponseEntity.ok(authService.resetPassword(request));
    }

    @PostMapping("/change-password")
    @Operation(summary = "Change password for currently authenticated user (clears mustChangePassword flag)")
    public ResponseEntity<GenericMessageResponse> changePassword(@AuthenticationPrincipal UserPrincipal principal,
                                                                 @Valid @RequestBody ChangePasswordRequest request) {
        return ResponseEntity.ok(authService.changePassword(principal.getId(), request));
    }

    private void setRefreshCookie(HttpServletResponse response, String tokenValue, long maxAgeSeconds) {
        boolean isProd = Arrays.asList(environment.getActiveProfiles()).contains("prod");
        ResponseCookie cookie = ResponseCookie.from(REFRESH_COOKIE_NAME, tokenValue)
                .httpOnly(true)
                .secure(isProd)
                .sameSite("Strict")
                .path("/api/auth")
                .maxAge(maxAgeSeconds)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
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

    private void validateCsrfForCookieEndpoint(HttpServletRequest request) {
        String origin = request.getHeader("Origin");
        String referer = request.getHeader("Referer");
        String xRequestedWith = request.getHeader("X-Requested-With");

        List<String> allowed = Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();

        if (origin != null && !origin.isBlank()) {
            if (!allowed.contains(origin)) {
                throw new AccessDeniedException("CSRF origin mismatch");
            }
            return;
        }
        if (referer != null && !referer.isBlank()) {
            boolean matches = allowed.stream().anyMatch(referer::startsWith);
            if (!matches) {
                throw new AccessDeniedException("CSRF referer mismatch");
            }
            return;
        }
        if (!"XMLHttpRequest".equals(xRequestedWith)) {
            throw new AccessDeniedException("Missing CSRF protection header");
        }
    }

    private String extractClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
