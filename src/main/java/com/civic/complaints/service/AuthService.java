package com.civic.complaints.service;

import com.civic.complaints.dto.auth.*;
import com.civic.complaints.entity.*;
import com.civic.complaints.exception.BusinessException;
import com.civic.complaints.exception.ConflictException;
import com.civic.complaints.exception.ResourceNotFoundException;
import com.civic.complaints.repository.DepartmentRepository;
import com.civic.complaints.repository.OfficerRepository;
import com.civic.complaints.repository.UserRepository;
import com.civic.complaints.repository.WardRepository;
import com.civic.complaints.security.*;
import com.civic.complaints.service.admin.AdminAuditService;
import com.civic.complaints.service.notification.MailEvents;
import com.civic.complaints.service.notification.MailTemplate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class AuthService {

    private static final int MAX_FAILED_LOGINS = 5;
    private static final Duration LOCKOUT_DURATION = Duration.ofMinutes(15);
    // Pre-computed dummy BCrypt(12) hash used to equalize login response timing when user does not exist
    private static final String DUMMY_BCRYPT_HASH = "$2a$12$R9h/cIPz0gi.URNNX3kh2OPST9/PgBkqquzi.Ss7KIUgO2t0jWMUW";

    private static final String GENERIC_REGISTER_MSG = "If the provided details are eligible, a verification OTP has been sent.";
    private static final String GENERIC_OTP_MSG = "If an eligible account matches the provided identifier, an OTP has been sent.";
    private static final String GENERIC_CONTACT_CHANGE_MSG = "If the contact is eligible, a verification OTP has been sent.";
    private static final java.util.Set<String> ALLOWED_PREF_KEYS = java.util.Set.of("emailUpdates", "slaAlerts");

    private final UserRepository userRepository;
    private final OfficerRepository officerRepository;
    private final DepartmentRepository departmentRepository;
    private final WardRepository wardRepository;
    private final PasswordEncoder passwordEncoder;
    private final PasswordPolicyService passwordPolicyService;
    private final HmacOtpService otpService;
    private final OtpDispatcher otpDispatcher;
    private final JwtService jwtService;
    private final RefreshTokenService refreshTokenService;
    private final UserDetailsServiceImpl userDetailsService;
    private final UserAuthStateService userAuthStateService;
    private final ApplicationEventPublisher eventPublisher;
    private final AdminAuditService adminAuditService;
    private final GoogleTokenVerifierService googleTokenVerifierService;
    private final Clock clock;

    public record AuthResult(AuthResponse response, String rawRefreshToken) {}

    @Transactional
    public GenericMessageResponse register(RegisterRequest request) {
        String email = ContactNormalizer.normalizeEmail(request.getEmail());
        String mobile = ContactNormalizer.normalizeMobile(request.getMobile());

        if (email == null && mobile == null) {
            throw new BusinessException("Either email or mobile number must be provided");
        }

        passwordPolicyService.validate(request.getPassword());

        boolean emailExists = email != null && userRepository.existsByEmailIgnoreCase(email);
        boolean mobileExists = mobile != null && userRepository.existsByMobile(mobile);

        if (emailExists || mobileExists) {
            // Perform dummy hash & OTP HMAC to mitigate timing enumeration, and return generic success message
            passwordEncoder.matches(request.getPassword(), DUMMY_BCRYPT_HASH);
            otpService.computeHmac("dummy:" + request.getPassword());
            return new GenericMessageResponse(GENERIC_REGISTER_MSG);
        }

        User user = User.builder()
                .fullName(request.getFullName().trim())
                .email(email)
                .mobile(mobile)
                .passwordHash(passwordEncoder.encode(request.getPassword()))
                .role(Role.CITIZEN)
                .preferredLanguage("ta".equalsIgnoreCase(request.getPreferredLanguage()) ? "ta" : "en")
                .mustChangePassword(false)
                .isActive(false) // Activated only upon OTP verification
                .build();

        userRepository.save(user);

        String otpIdentifier = email != null ? email : mobile;
        String otp = otpService.generateOtp(otpIdentifier, OtpPurpose.SIGNUP, false);
        otpDispatcher.dispatchOtp(otpIdentifier, otp, OtpPurpose.SIGNUP);

        return new GenericMessageResponse(GENERIC_REGISTER_MSG);
    }

    @Transactional
    public GenericMessageResponse verifyOtp(VerifyOtpRequest request) {
        String identifier = ContactNormalizer.normalizeIdentifier(request.getIdentifier());
        OtpPurpose purpose = request.getPurpose() != null ? request.getPurpose() : OtpPurpose.SIGNUP;

        boolean valid = otpService.verifyOtp(identifier, request.getOtp(), purpose);
        if (!valid) {
            throw new BusinessException("Invalid or expired OTP");
        }

        if (purpose == OtpPurpose.SIGNUP) {
            User user = userRepository.findByEmailOrMobile(identifier)
                    .orElseThrow(() -> new BusinessException("Invalid or expired OTP"));
            user.setActive(true);
            userRepository.save(user);
        }

        return new GenericMessageResponse("OTP verified successfully.");
    }

    @Transactional
    public GenericMessageResponse resendOtp(ResendOtpRequest request) {
        String identifier = ContactNormalizer.normalizeIdentifier(request.getIdentifier());
        OtpPurpose purpose = request.getPurpose() != null ? request.getPurpose() : OtpPurpose.SIGNUP;

        Optional<User> userOpt = userRepository.findByEmailOrMobile(identifier);
        if (userOpt.isEmpty()) {
            otpService.computeHmac("dummy:" + identifier);
            return new GenericMessageResponse(GENERIC_OTP_MSG);
        }

        User user = userOpt.get();
        if (purpose == OtpPurpose.SIGNUP && user.isActive()) {
            otpService.computeHmac("dummy:" + identifier);
            return new GenericMessageResponse(GENERIC_OTP_MSG);
        }
        if (user.getAnonymizedAt() != null || (purpose == OtpPurpose.PASSWORD_RESET && !user.isActive())) {
            otpService.computeHmac("dummy:" + identifier);
            return new GenericMessageResponse(GENERIC_OTP_MSG);
        }

        String otp = otpService.generateOtp(identifier, purpose, true);
        otpDispatcher.dispatchOtp(identifier, otp, purpose);
        return new GenericMessageResponse(GENERIC_OTP_MSG);
    }

    @Transactional(noRollbackFor = BadCredentialsException.class)
    public AuthResult login(LoginRequest request) {
        String identifier = ContactNormalizer.normalizeIdentifier(request.getIdentifier());
        Optional<User> userOpt = userRepository.findByEmailOrMobile(identifier);

        if (userOpt.isEmpty()) {
            // Equalize timing with BCrypt verification against dummy hash
            passwordEncoder.matches(request.getPassword(), DUMMY_BCRYPT_HASH);
            throw new BadCredentialsException("Invalid credentials");
        }

        User user = userOpt.get();
        Instant now = clock.instant();

        // Check lockout
        if (user.getLockedUntil() != null && user.getLockedUntil().isAfter(now)) {
            passwordEncoder.matches(request.getPassword(), DUMMY_BCRYPT_HASH);
            throw new BadCredentialsException("Invalid credentials");
        }

        boolean passwordMatches = passwordEncoder.matches(request.getPassword(), user.getPasswordHash());
        if (!passwordMatches || !user.isActive() || user.getAnonymizedAt() != null) {
            if (user.isActive() && user.getAnonymizedAt() == null) {
                int attempts = user.getFailedLoginAttempts() + 1;
                user.setFailedLoginAttempts(attempts);
                if (attempts >= MAX_FAILED_LOGINS) {
                    user.setLockedUntil(now.plus(LOCKOUT_DURATION));
                    log.warn("Account temporarily locked due to repeated failed logins for userId={}", user.getId());
                }
                userRepository.save(user);
            }
            throw new BadCredentialsException("Invalid credentials");
        }

        // Reset failed login counter and record lastLoginAt without bumping admin optimistic lock version
        if (user.getFailedLoginAttempts() > 0 || user.getLockedUntil() != null) {
            user.setFailedLoginAttempts(0);
            user.setLockedUntil(null);
            userRepository.save(user);
        }
        userRepository.recordLastLoginAt(user.getId(), now);

        UserPrincipal principal = userDetailsService.toPrincipal(user);
        String accessToken = jwtService.generateAccessToken(principal);
        String refreshToken = refreshTokenService.createToken(user.getId());

        return new AuthResult(
                AuthResponse.builder()
                        .accessToken(accessToken)
                        .expiresInSeconds(jwtService.getExpirationSeconds())
                        .user(buildUserProfile(user, principal))
                        .build(),
                refreshToken
        );
    }

    @Transactional
    public AuthResult loginWithGoogle(GoogleAuthRequest request) {
        GoogleTokenVerifierService.GoogleIdentity identity = googleTokenVerifierService.verifyIdToken(request.getIdToken());
        String email = ContactNormalizer.normalizeEmail(identity.email());
        if (email == null) {
            throw new BadCredentialsException("Google credential does not provide a valid email");
        }

        Instant now = clock.instant();
        Optional<User> existingOpt = userRepository.findByGoogleSub(identity.subject())
                .or(() -> userRepository.findByEmailIgnoreCase(email));

        User user;
        if (existingOpt.isPresent()) {
            user = existingOpt.get();
            if (user.getAnonymizedAt() != null
                    || user.getSuspendedAt() != null
                    || (user.getLockedUntil() != null && user.getLockedUntil().isAfter(now))) {
                throw new BadCredentialsException("Account disabled or locked");
            }
            if (user.getGoogleSub() != null && !user.getGoogleSub().equals(identity.subject())) {
                throw new BadCredentialsException("Google account mismatch for this user");
            }
            if (!user.isActive()) {
                // Allow completing a pending unverified Citizen signup once Google verifies their email,
                // while keeping suspended/deactivated staff accounts blocked.
                if (user.getRole() == Role.CITIZEN && "LOCAL".equals(user.getAuthProvider())) {
                    user.setActive(true);
                } else {
                    throw new BadCredentialsException("Account disabled or locked");
                }
            }
            boolean dirty = false;
            if (user.getGoogleSub() == null) {
                user.setGoogleSub(identity.subject());
                dirty = true;
            }
            if (user.getFailedLoginAttempts() > 0 || user.getLockedUntil() != null) {
                user.setFailedLoginAttempts(0);
                user.setLockedUntil(null);
                dirty = true;
            }
            if (dirty) {
                user = userRepository.save(user);
            }
        } else {
            byte[] randomBytes = new byte[32];
            new java.security.SecureRandom().nextBytes(randomBytes);
            String placeholderSecret = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes);
            String cleanName = identity.fullName().replaceAll("[\\p{Cntrl}]", " ").trim();
            if (cleanName.length() < 2) {
                cleanName = email.substring(0, Math.min(email.indexOf('@'), 60));
            }
            if (cleanName.length() > 150) {
                cleanName = cleanName.substring(0, 150);
            }
            user = userRepository.save(User.builder()
                    .fullName(cleanName)
                    .email(email)
                    .passwordHash(passwordEncoder.encode(placeholderSecret))
                    .role(Role.CITIZEN)
                    .authProvider("GOOGLE")
                    .googleSub(identity.subject())
                    .preferredLanguage("ta".equalsIgnoreCase(request.getPreferredLanguage()) ? "ta" : "en")
                    .mustChangePassword(false)
                    .isActive(true)
                    .build());
        }

        userRepository.recordLastLoginAt(user.getId(), now);

        UserPrincipal principal = userDetailsService.toPrincipal(user);
        String accessToken = jwtService.generateAccessToken(principal);
        String refreshToken = refreshTokenService.createToken(user.getId());

        return new AuthResult(
                AuthResponse.builder()
                        .accessToken(accessToken)
                        .expiresInSeconds(jwtService.getExpirationSeconds())
                        .user(buildUserProfile(user, principal))
                        .build(),
                refreshToken
        );
    }

    @Transactional(noRollbackFor = BusinessException.class)
    public AuthResult refresh(String rawRefreshToken) {
        RefreshTokenService.RotationResult rotation = refreshTokenService.rotateToken(rawRefreshToken);
        User user = userRepository.findById(rotation.userId())
                .orElseThrow(() -> new BadCredentialsException("Invalid session"));

        if (!user.isActive() || user.getAnonymizedAt() != null
                || (user.getLockedUntil() != null && user.getLockedUntil().isAfter(clock.instant()))) {
            refreshTokenService.revokeAllForUser(user.getId());
            userAuthStateService.evict(user.getId());
            throw new BadCredentialsException("Account disabled or locked");
        }

        UserPrincipal principal = userDetailsService.toPrincipal(user);
        String newAccessToken = jwtService.generateAccessToken(principal);

        return new AuthResult(
                AuthResponse.builder()
                        .accessToken(newAccessToken)
                        .expiresInSeconds(jwtService.getExpirationSeconds())
                        .user(buildUserProfile(user, principal))
                        .build(),
                rotation.newRawToken()
        );
    }

    @Transactional
    public void logout(String rawRefreshToken) {
        refreshTokenService.revokeToken(rawRefreshToken);
    }

    @Transactional
    public GenericMessageResponse forgotPassword(ForgotPasswordRequest request) {
        String identifier = ContactNormalizer.normalizeIdentifier(request.getIdentifier());
        Optional<User> userOpt = userRepository.findByEmailOrMobile(identifier);

        if (userOpt.isEmpty() || !userOpt.get().isActive() || userOpt.get().getAnonymizedAt() != null) {
            otpService.computeHmac("dummy:" + identifier);
            return new GenericMessageResponse(GENERIC_OTP_MSG);
        }

        String otp = otpService.generateOtp(identifier, OtpPurpose.PASSWORD_RESET, true);
        otpDispatcher.dispatchOtp(identifier, otp, OtpPurpose.PASSWORD_RESET);
        return new GenericMessageResponse(GENERIC_OTP_MSG);
    }

    @Transactional
    public GenericMessageResponse resetPassword(ResetPasswordRequest request) {
        String identifier = ContactNormalizer.normalizeIdentifier(request.getIdentifier());
        passwordPolicyService.validate(request.getNewPassword());

        boolean valid = otpService.verifyOtp(identifier, request.getOtp(), OtpPurpose.PASSWORD_RESET);
        if (!valid) {
            throw new BusinessException("Invalid or expired OTP");
        }

        User user = userRepository.findByEmailOrMobile(identifier)
                .orElseThrow(() -> new BusinessException("Invalid or expired OTP"));
        if (!user.isActive() || user.getAnonymizedAt() != null) {
            throw new BusinessException("Invalid or expired OTP");
        }

        user.setPasswordHash(passwordEncoder.encode(request.getNewPassword()));
        user.setMustChangePassword(false);
        user.setFailedLoginAttempts(0);
        user.setLockedUntil(null);
        user.setTokenVersion(user.getTokenVersion() + 1);
        userRepository.save(user);

        refreshTokenService.revokeAllForUser(user.getId());
        userAuthStateService.evict(user.getId());
        publishPasswordChangedNotification(user);
        return new GenericMessageResponse("Password reset successfully.");
    }

    @Transactional
    public GenericMessageResponse changePassword(UUID userId, ChangePasswordRequest request) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));

        if (!passwordEncoder.matches(request.getCurrentPassword(), user.getPasswordHash())) {
            throw new BusinessException("Current password is incorrect");
        }
        if (request.getCurrentPassword().equals(request.getNewPassword())) {
            throw new BusinessException("New password must differ from current password");
        }

        passwordPolicyService.validate(request.getNewPassword());

        user.setPasswordHash(passwordEncoder.encode(request.getNewPassword()));
        user.setMustChangePassword(false);
        user.setTokenVersion(user.getTokenVersion() + 1);
        userRepository.save(user);

        refreshTokenService.revokeAllForUser(user.getId());
        userAuthStateService.evict(user.getId());
        publishPasswordChangedNotification(user);
        return new GenericMessageResponse("Password changed successfully.");
    }

    @Transactional(readOnly = true)
    public UserProfileDto getCurrentUserProfile(UUID userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        UserPrincipal principal = userDetailsService.toPrincipal(user);
        return buildUserProfile(user, principal);
    }

    @Transactional
    public UserProfileDto createOfficer(CreateOfficerRequest request) {
        if (request.getRequestedRole() != null && !request.getRequestedRole().isBlank()
                && !"OFFICER".equalsIgnoreCase(request.getRequestedRole().trim())) {
            throw new BusinessException("Officer creation only permits OFFICER role; ADMIN cannot be created or assigned.");
        }
        passwordPolicyService.validate(request.getTemporaryPassword());

        String email = request.getEmail().trim().toLowerCase();
        String mobile = normalizeMobile(request.getMobile());

        if (userRepository.existsByEmailIgnoreCase(email) || userRepository.existsByMobile(mobile)) {
            throw new BusinessException("Email or mobile is already registered");
        }
        if (!departmentRepository.existsById(request.getDepartmentId())) {
            throw new ResourceNotFoundException("Department not found");
        }
        Department department = departmentRepository.findById(request.getDepartmentId())
                .orElseThrow(() -> new ResourceNotFoundException("Department not found"));
        if (request.getWardId() != null && !wardRepository.existsById(request.getWardId())) {
            throw new ResourceNotFoundException("Ward not found");
        }
        if (request.getLevel() <= 1 && request.getWardId() == null) {
            throw new BusinessException("Field Officers (Level 0) and Supervisors (Level 1) must be assigned to a ward");
        }
        if (Integer.valueOf(2).equals(request.getLevel())
                && officerRepository.existsOtherActiveDeptHead(request.getDepartmentId(), null)) {
            throw new ConflictException("Department already has an active Department Head (Level 2). Use replace-head to swap heads.");
        }

        User user = User.builder()
                .fullName(request.getFullName().trim())
                .email(email)
                .mobile(mobile)
                .passwordHash(passwordEncoder.encode(request.getTemporaryPassword()))
                .role(Role.OFFICER)
                .mustChangePassword(true)
                .isActive(true)
                .build();

        user = userRepository.save(user);

        Officer officer = Officer.builder()
                .user(user)
                .departmentId(request.getDepartmentId())
                .wardId(request.getWardId())
                .level(request.getLevel())
                .designation(request.getDesignation().trim())
                .isActive(true)
                .build();

        officer = officerRepository.save(officer);

        adminAuditService.record("CREATE", "OFFICER", officer.getId(), null, java.util.Map.of(
                "officerId", officer.getId().toString(),
                "userId", user.getId().toString(),
                "departmentId", officer.getDepartmentId().toString(),
                "level", officer.getLevel()
        ));

        // Notify officer account exists without ever sending credentials/password via email
        eventPublisher.publishEvent(new MailEvents.NotificationEmailEvent(
                user.getId(),
                null,
                user.getEmail(),
                user.getPreferredLanguage(),
                MailTemplate.OFFICER_CREATED,
                java.util.Map.of(
                        "recipientName", user.getFullName(),
                        "roleLabel", department.getName(),
                        "levelLabel", "Level " + officer.getLevel()
                )
        ));

        return UserProfileDto.builder()
                .id(user.getId())
                .fullName(user.getFullName())
                .email(user.getEmail())
                .mobile(user.getMobile())
                .role(user.getRole())
                .mustChangePassword(user.isMustChangePassword())
                .level(officer.getLevel())
                .departmentId(officer.getDepartmentId())
                .wardId(officer.getWardId())
                .designation(officer.getDesignation())
                .preferredLanguage(user.getPreferredLanguage())
                .notificationPreferences(user.getNotificationPreferences())
                .build();
    }

    @Transactional
    public UserProfileDto updateProfile(UUID userId, com.civic.complaints.dto.auth.UserProfileDtos.UpdateProfileRequest request) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));

        if (request.getFullName() != null && !request.getFullName().isBlank()) {
            user.setFullName(request.getFullName().trim());
        }
        if (request.getPreferredLanguage() != null && !request.getPreferredLanguage().isBlank()) {
            user.setPreferredLanguage("ta".equalsIgnoreCase(request.getPreferredLanguage()) ? "ta" : "en");
        }
        if (request.getNotificationPreferences() != null) {
            java.util.Map<String, Boolean> updatedPrefs = new java.util.LinkedHashMap<>();
            if (user.getNotificationPreferences() != null) {
                updatedPrefs.putAll(user.getNotificationPreferences());
            } else {
                updatedPrefs.put("emailUpdates", true);
                updatedPrefs.put("slaAlerts", true);
            }
            for (var entry : request.getNotificationPreferences().entrySet()) {
                if (ALLOWED_PREF_KEYS.contains(entry.getKey()) && entry.getValue() != null) {
                    updatedPrefs.put(entry.getKey(), entry.getValue());
                }
            }
            user.setNotificationPreferences(updatedPrefs);
        }

        user = userRepository.saveAndFlush(user);
        userAuthStateService.evict(user.getId());
        return buildUserProfile(user, userDetailsService.toPrincipal(user));
    }

    @Transactional
    public GenericMessageResponse requestContactChange(
            UUID userId, com.civic.complaints.dto.auth.UserProfileDtos.RequestContactChangeRequest request) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));

        NormalizedContact target = validateAndNormalizeContactTarget(request.getChannel(), request.getNewContact());
        boolean alreadyInUse = isContactTakenOrSame(user, request.getChannel(), target.value());
        if (alreadyInUse) {
            otpService.computeHmac("dummy-cc:" + userId + ":" + target.value());
            return new GenericMessageResponse(GENERIC_CONTACT_CHANGE_MSG);
        }

        String otpKey = "contact-change:" + userId + ":" + target.value();
        String otp = otpService.generateOtp(otpKey, target.purpose(), true);
        otpDispatcher.dispatchOtpForUser(user, target.value(), otp, target.purpose());
        return new GenericMessageResponse(GENERIC_CONTACT_CHANGE_MSG);
    }

    @Transactional
    public UserProfileDto verifyContactChange(
            UUID userId, com.civic.complaints.dto.auth.UserProfileDtos.VerifyContactChangeRequest request) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));

        NormalizedContact target = validateAndNormalizeContactTarget(request.getChannel(), request.getNewContact());
        String otpKey = "contact-change:" + userId + ":" + target.value();
        boolean valid = otpService.verifyOtp(otpKey, request.getOtp(), target.purpose());
        if (!valid) {
            throw new BusinessException("Invalid or expired OTP");
        }

        if (isContactTakenOrSame(user, request.getChannel(), target.value())) {
            throw new ConflictException("The requested contact is already in use.");
        }

        if (request.getChannel() == com.civic.complaints.dto.auth.UserProfileDtos.ContactChannel.EMAIL) {
            user.setEmail(target.value());
        } else {
            user.setMobile(target.value());
        }
        user = userRepository.saveAndFlush(user);
        userAuthStateService.evict(user.getId());
        return buildUserProfile(user, userDetailsService.toPrincipal(user));
    }

    private record NormalizedContact(String value, OtpPurpose purpose) {}

    private NormalizedContact validateAndNormalizeContactTarget(
            com.civic.complaints.dto.auth.UserProfileDtos.ContactChannel channel, String raw) {
        if (channel == com.civic.complaints.dto.auth.UserProfileDtos.ContactChannel.EMAIL) {
            String normalized = ContactNormalizer.normalizeEmail(raw);
            if (normalized == null || !normalized.matches("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")) {
                throw new BusinessException("Invalid email format");
            }
            return new NormalizedContact(normalized, OtpPurpose.CONTACT_CHANGE_EMAIL);
        }
        String normalized = ContactNormalizer.normalizeMobile(raw);
        if (normalized == null || !normalized.matches("^\\+[1-9]\\d{7,14}$")) {
            throw new BusinessException("Invalid mobile number format");
        }
        return new NormalizedContact(normalized, OtpPurpose.CONTACT_CHANGE_MOBILE);
    }

    private boolean isContactTakenOrSame(
            User user, com.civic.complaints.dto.auth.UserProfileDtos.ContactChannel channel, String normalizedValue) {
        if (channel == com.civic.complaints.dto.auth.UserProfileDtos.ContactChannel.EMAIL) {
            if (normalizedValue.equalsIgnoreCase(user.getEmail())) {
                return true;
            }
            return userRepository.existsByEmailIgnoreCase(normalizedValue);
        }
        if (normalizedValue.equals(user.getMobile())) {
            return true;
        }
        return userRepository.existsByMobile(normalizedValue);
    }

    private void publishPasswordChangedNotification(User user) {
        if (user.getEmail() != null && !user.getEmail().isBlank()) {
            eventPublisher.publishEvent(new MailEvents.NotificationEmailEvent(
                    user.getId(),
                    null,
                    user.getEmail(),
                    user.getPreferredLanguage(),
                    MailTemplate.PASSWORD_CHANGED,
                    java.util.Map.of("recipientName", user.getFullName())
            ));
        }
    }

    private UserProfileDto buildUserProfile(User user, UserPrincipal principal) {
        UUID officerId = null;
        String designation = null;
        String departmentName = null;
        Integer wardNumber = null;
        String wardName = null;
        UUID deptId = principal.getDepartmentId();
        UUID wardId = principal.getWardId();

        if (user.getRole() == Role.OFFICER) {
            Officer officer = officerRepository.findByUserId(user.getId()).orElse(null);
            if (officer != null) {
                officerId = officer.getId();
                designation = officer.getDesignation();
                if (deptId == null) deptId = officer.getDepartmentId();
                if (wardId == null) wardId = officer.getWardId();
            }
            if (deptId != null) {
                departmentName = departmentRepository.findById(deptId).map(Department::getName).orElse(null);
            }
            if (wardId != null) {
                Ward ward = wardRepository.findById(wardId).orElse(null);
                if (ward != null) {
                    wardNumber = ward.getWardNumber();
                    wardName = ward.getName();
                }
            }
        }
        return UserProfileDto.builder()
                .id(user.getId())
                .fullName(user.getFullName())
                .email(user.getEmail())
                .mobile(user.getMobile())
                .role(user.getRole())
                .mustChangePassword(user.isMustChangePassword())
                .level(principal.getOfficerLevel())
                .officerId(officerId)
                .departmentId(deptId)
                .departmentName(departmentName)
                .wardId(wardId)
                .wardNumber(wardNumber)
                .wardName(wardName)
                .designation(designation)
                .preferredLanguage(user.getPreferredLanguage())
                .notificationPreferences(user.getNotificationPreferences())
                .createdAt(user.getCreatedAt())
                .build();
    }

    private static String normalizeMobile(String raw) {
        return ContactNormalizer.normalizeMobile(raw);
    }
}
