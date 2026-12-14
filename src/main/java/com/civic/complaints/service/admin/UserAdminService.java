package com.civic.complaints.service.admin;

import com.civic.complaints.dto.admin.AdminUserDtos.*;
import com.civic.complaints.dto.admin.PageResponse;
import com.civic.complaints.entity.*;
import com.civic.complaints.exception.BusinessException;
import com.civic.complaints.exception.ConflictException;
import com.civic.complaints.exception.ResourceNotFoundException;
import com.civic.complaints.repository.*;
import com.civic.complaints.security.*;
import com.civic.complaints.service.OtpDispatcher;
import com.civic.complaints.service.notification.EmailService;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class UserAdminService {

    private static final String ANONYMIZE_PHRASE = "ANONYMIZE";
    private static final Set<String> ALLOWED_SORTS = Set.of("fullName", "role", "createdAt", "lastLoginAt", "isActive");

    private final UserRepository userRepository;
    private final OfficerRepository officerRepository;
    private final DepartmentRepository departmentRepository;
    private final WardRepository wardRepository;
    private final ComplaintRepository complaintRepository;
    private final RefreshTokenService refreshTokenService;
    private final UserAuthStateService userAuthStateService;
    private final OfficerReassignmentHook reassignmentHook;
    private final RateLimitService rateLimitService;
    private final HmacOtpService otpService;
    private final OtpDispatcher otpDispatcher;
    private final PasswordEncoder passwordEncoder;
    private final AdminAuditService auditService;
    private final AdminSupport adminSupport;
    private final AccessPolicy accessPolicy;
    private final Clock clock;

    @Value("${app.admin.reveal-contact-rate-limit-per-min:10}")
    private int revealRateLimitPerMin;

    @Value("${app.admin.password-reset-rate-limit-per-min:10}")
    private int resetRateLimitPerMin;

    @Transactional(readOnly = true)
    public PageResponse<AdminUserSummaryDto> list(Role role,
                                                  Integer level,
                                                  UserAccountStatus status,
                                                  UUID departmentId,
                                                  UUID wardId,
                                                  String search,
                                                  int page,
                                                  int size,
                                                  String sortBy,
                                                  String direction) {
        Pageable pageable = adminSupport.buildPageable(page, size, sortBy, direction, ALLOWED_SORTS, "createdAt");

        Specification<User> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();

            if (role != null) {
                predicates.add(cb.equal(root.get("role"), role));
            }
            if (status != null) {
                switch (status) {
                    case ACTIVE -> {
                        predicates.add(cb.isTrue(root.get("isActive")));
                        predicates.add(cb.isFalse(root.get("postingRestricted")));
                        predicates.add(cb.isNull(root.get("anonymizedAt")));
                    }
                    case SUSPENDED -> {
                        predicates.add(cb.isFalse(root.get("isActive")));
                        predicates.add(cb.isNull(root.get("anonymizedAt")));
                    }
                    case RESTRICTED -> {
                        predicates.add(cb.isTrue(root.get("isActive")));
                        predicates.add(cb.isTrue(root.get("postingRestricted")));
                        predicates.add(cb.isNull(root.get("anonymizedAt")));
                    }
                    case ANONYMIZED -> predicates.add(cb.isNotNull(root.get("anonymizedAt")));
                }
            }
            if (level != null || departmentId != null || wardId != null) {
                Subquery<UUID> officerSub = query.subquery(UUID.class);
                Root<Officer> oRoot = officerSub.from(Officer.class);
                List<Predicate> subPreds = new ArrayList<>();
                if (level != null) {
                    subPreds.add(cb.equal(oRoot.get("level"), level));
                }
                if (departmentId != null) {
                    subPreds.add(cb.equal(oRoot.get("departmentId"), departmentId));
                }
                if (wardId != null) {
                    subPreds.add(cb.equal(oRoot.get("wardId"), wardId));
                }
                officerSub.select(oRoot.get("user").get("id")).where(subPreds.toArray(new Predicate[0]));
                predicates.add(root.get("id").in(officerSub));
            }
            if (search != null && !search.isBlank()) {
                String trimmed = search.trim();
                String plainLike = "%" + escapeLike(trimmed.toLowerCase(Locale.ROOT)) + "%";
                String maskedLike = "%" + toMaskedSearchLike(trimmed.toLowerCase(Locale.ROOT)) + "%";

                Subquery<UUID> desigSub = query.subquery(UUID.class);
                Root<Officer> oRoot = desigSub.from(Officer.class);
                desigSub.select(oRoot.get("id")).where(
                        cb.equal(oRoot.get("user").get("id"), root.get("id")),
                        cb.like(cb.lower(oRoot.get("designation")), plainLike, '\\')
                );

                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("fullName")), plainLike, '\\'),
                        cb.like(cb.lower(cb.coalesce(root.get("email"), "")), maskedLike, '\\'),
                        cb.like(cb.lower(cb.coalesce(root.get("mobile"), "")), maskedLike, '\\'),
                        cb.exists(desigSub)
                ));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };

        Page<User> usersPage = userRepository.findAll(spec, pageable);
        Map<UUID, Officer> officersByUserId = loadOfficersMap(usersPage.getContent());
        Map<UUID, Department> deptMap = loadDepartmentsMap(officersByUserId.values());
        Map<UUID, Ward> wardMap = loadWardsMap(officersByUserId.values());

        Page<AdminUserSummaryDto> mapped = usersPage.map(u -> toSummaryDto(
                u,
                officersByUserId.get(u.getId()),
                deptMap,
                wardMap
        ));
        return PageResponse.from(mapped);
    }

    @Transactional(readOnly = true)
    public AdminUserDetailDto get(UUID userId) {
        User user = loadUser(userId);
        Officer officer = user.getRole() == Role.OFFICER
                ? officerRepository.findByUserId(user.getId()).orElse(null)
                : null;
        Department dept = (officer != null && officer.getDepartmentId() != null)
                ? departmentRepository.findById(officer.getDepartmentId()).orElse(null)
                : null;
        Ward ward = (officer != null && officer.getWardId() != null)
                ? wardRepository.findById(officer.getWardId()).orElse(null)
                : null;

        Map<String, Long> counts = new LinkedHashMap<>();
        long total = 0L;
        List<Object[]> rows = (user.getRole() == Role.OFFICER && officer != null)
                ? complaintRepository.countOfficerAssignedComplaintsByStatus(officer.getId())
                : complaintRepository.countCitizenComplaintsByStatus(user.getId());
        for (Object[] row : rows) {
            String statusKey = String.valueOf(row[0]);
            long cnt = ((Number) row[1]).longValue();
            counts.put(statusKey, cnt);
            total += cnt;
        }

        return AdminUserDetailDto.builder()
                .id(user.getId())
                .fullName(user.getFullName())
                .maskedEmail(maskEmailSafe(user.getEmail()))
                .maskedMobile(maskMobileSafe(user.getMobile()))
                .role(user.getRole())
                .status(resolveStatus(user))
                .active(user.isActive())
                .postingRestricted(user.isPostingRestricted())
                .restrictionReason(user.getRestrictionReason())
                .restrictedAt(user.getRestrictedAt())
                .suspensionReason(user.getSuspensionReason())
                .suspendedAt(user.getSuspendedAt())
                .anonymizedAt(user.getAnonymizedAt())
                .mustChangePassword(user.isMustChangePassword())
                .preferredLanguage(user.getPreferredLanguage())
                .createdAt(user.getCreatedAt())
                .updatedAt(user.getUpdatedAt())
                .lastLoginAt(user.getLastLoginAt())
                .version(user.getVersion())
                .officerId(officer != null ? officer.getId() : null)
                .level(officer != null ? officer.getLevel() : null)
                .departmentId(dept != null ? dept.getId() : (officer != null ? officer.getDepartmentId() : null))
                .departmentName(dept != null ? dept.getName() : null)
                .wardId(ward != null ? ward.getId() : (officer != null ? officer.getWardId() : null))
                .wardNumber(ward != null ? ward.getWardNumber() : null)
                .wardName(ward != null ? ward.getName() : null)
                .designation(officer != null ? officer.getDesignation() : null)
                .complaintCountsByStatus(counts)
                .totalComplaints(total)
                .build();
    }

    @Transactional
    public RevealedContactDto revealContact(UUID userId, ReasonedUserActionRequest req) {
        rejectRoleTampering(req.getRequestedRole());
        enforceAdminActionRateLimit("reveal-contact", revealRateLimitPerMin);

        User user = loadUser(userId);
        adminSupport.requireMatchingVersion(user.getVersion(), req.getVersion(), "User");
        if (user.getAnonymizedAt() != null) {
            throw new ConflictException("Cannot reveal contact details for an anonymized account");
        }

        String reason = adminSupport.sanitize(req.getReason());
        Map<String, Object> before = snapshotUser(user);
        Map<String, Object> after = new LinkedHashMap<>(before);
        after.put("contactRevealed", true);

        auditService.record("REVEAL_CONTACT", "USER", user.getId(), reason, before, after);

        return RevealedContactDto.builder()
                .userId(user.getId())
                .email(user.getEmail())
                .mobile(user.getMobile())
                .revealedAt(clock.instant())
                .build();
    }

    @Transactional
    public AdminUserDetailDto suspend(UUID userId, ReasonedUserActionRequest req) {
        rejectRoleTampering(req.getRequestedRole());
        User user = loadUser(userId);
        requireNotSuperAdminTarget(user);
        adminSupport.requireMatchingVersion(user.getVersion(), req.getVersion(), "User");

        if (user.getAnonymizedAt() != null) {
            throw new ConflictException("User account has already been anonymized");
        }
        if (!user.isActive()) {
            throw new ConflictException("User is already suspended");
        }

        String reason = adminSupport.sanitize(req.getReason());
        Instant now = clock.instant();
        Map<String, Object> before = snapshotUser(user);

        user.setActive(false);
        user.setSuspensionReason(reason);
        user.setSuspendedAt(now);
        user.setTokenVersion(user.getTokenVersion() + 1);
        userRepository.saveAndFlush(user);

        refreshTokenService.revokeAllForUser(user.getId());
        userAuthStateService.evict(user.getId());

        int flaggedCount = 0;
        if (user.getRole() == Role.OFFICER) {
            flaggedCount = handleOfficerDeactivationCleanup(user.getId());
        }

        Map<String, Object> after = snapshotUser(user);
        if (flaggedCount > 0) {
            after.put("reassignmentFlaggedCount", flaggedCount);
        }
        auditService.record("SUSPEND", "USER", user.getId(), reason, before, after);
        return get(user.getId());
    }

    @Transactional
    public AdminUserDetailDto reactivate(UUID userId, VersionedUserActionRequest req) {
        rejectRoleTampering(req.getRequestedRole());
        User user = loadUser(userId);
        adminSupport.requireMatchingVersion(user.getVersion(), req.getVersion(), "User");

        if (user.getAnonymizedAt() != null) {
            throw new ConflictException("Anonymized user accounts cannot be reactivated");
        }
        if (user.isActive()) {
            throw new ConflictException("User is already active");
        }

        Map<String, Object> before = snapshotUser(user);
        if (user.getRole() == Role.OFFICER) {
            Officer officer = officerRepository.findByUserId(user.getId()).orElse(null);
            if (officer != null
                    && Objects.equals(officer.getLevel(), 2)
                    && officerRepository.existsOtherActiveDeptHead(officer.getDepartmentId(), officer.getId())) {
                throw new ConflictException("Department already has an active Department Head (Level 2). Use replace-head to swap heads.");
            }
        }
        user.setActive(true);
        user.setSuspensionReason(null);
        user.setSuspendedAt(null);
        user.setFailedLoginAttempts(0);
        user.setLockedUntil(null);
        userRepository.saveAndFlush(user);
        userAuthStateService.evict(user.getId());

        if (user.getRole() == Role.OFFICER) {
            officerRepository.findByUserId(user.getId()).ifPresent(o -> {
                o.setActive(true);
                o.setUpdatedAt(clock.instant());
                officerRepository.saveAndFlush(o);
            });
        }

        String reason = adminSupport.sanitizeNullable(req.getReason());
        auditService.record("REACTIVATE", "USER", user.getId(), reason, before, snapshotUser(user));
        return get(user.getId());
    }

    @Transactional
    public AdminUserDetailDto restrictPosting(UUID userId, ReasonedUserActionRequest req) {
        rejectRoleTampering(req.getRequestedRole());
        User user = loadUser(userId);
        requireNotSuperAdminTarget(user);
        if (user.getRole() != Role.CITIZEN) {
            throw new BusinessException("Posting restrictions apply only to citizen accounts");
        }
        adminSupport.requireMatchingVersion(user.getVersion(), req.getVersion(), "User");

        if (user.getAnonymizedAt() != null) {
            throw new ConflictException("User account is anonymized");
        }
        if (user.isPostingRestricted()) {
            throw new ConflictException("Citizen is already restricted from posting complaints");
        }

        String reason = adminSupport.sanitize(req.getReason());
        Map<String, Object> before = snapshotUser(user);

        user.setPostingRestricted(true);
        user.setRestrictionReason(reason);
        user.setRestrictedAt(clock.instant());
        userRepository.saveAndFlush(user);
        userAuthStateService.evict(user.getId());

        auditService.record("RESTRICT_POSTING", "USER", user.getId(), reason, before, snapshotUser(user));
        return get(user.getId());
    }

    @Transactional
    public AdminUserDetailDto allowPosting(UUID userId, VersionedUserActionRequest req) {
        rejectRoleTampering(req.getRequestedRole());
        User user = loadUser(userId);
        adminSupport.requireMatchingVersion(user.getVersion(), req.getVersion(), "User");

        if (user.getAnonymizedAt() != null) {
            throw new ConflictException("Anonymized accounts cannot allow posting");
        }
        if (!user.isPostingRestricted()) {
            throw new ConflictException("User does not have an active posting restriction");
        }

        Map<String, Object> before = snapshotUser(user);
        user.setPostingRestricted(false);
        user.setRestrictionReason(null);
        user.setRestrictedAt(null);
        userRepository.saveAndFlush(user);
        userAuthStateService.evict(user.getId());

        String reason = adminSupport.sanitizeNullable(req.getReason());
        auditService.record("ALLOW_POSTING", "USER", user.getId(), reason, before, snapshotUser(user));
        return get(user.getId());
    }

    @Transactional
    public AdminUserDetailDto sendPasswordReset(UUID userId, VersionedUserActionRequest req) {
        rejectRoleTampering(req.getRequestedRole());
        enforceAdminActionRateLimit("send-password-reset", resetRateLimitPerMin);

        User user = loadUser(userId);
        adminSupport.requireMatchingVersion(user.getVersion(), req.getVersion(), "User");

        if (user.getAnonymizedAt() != null) {
            throw new ConflictException("Cannot send password reset to an anonymized user");
        }
        if (!user.isActive()) {
            throw new ConflictException("Reactivate the suspended account before sending a password reset");
        }
        if (user.getRole() != Role.CITIZEN) {
            throw new BusinessException("Use the officer temporary-password reset for officers; OTP reset is for citizens.");
        }

        String identifier = (user.getEmail() != null && !user.getEmail().isBlank())
                ? user.getEmail()
                : user.getMobile();
        if (identifier == null || identifier.isBlank()) {
            throw new BusinessException("User does not have a valid email or mobile for password reset");
        }

        String otp = otpService.generateOtp(identifier, OtpPurpose.PASSWORD_RESET, false);
        otpDispatcher.dispatchOtp(identifier, otp, OtpPurpose.PASSWORD_RESET);

        Map<String, Object> before = snapshotUser(user);
        Map<String, Object> after = snapshotUser(user);
        after.put("passwordResetTriggered", true);
        after.put("channel", identifier.contains("@") ? "EMAIL" : "SMS");

        String reason = adminSupport.sanitizeNullable(req.getReason());
        auditService.record("SEND_PASSWORD_RESET", "USER", user.getId(), reason, before, after);
        return get(user.getId());
    }

    @Transactional
    public AdminUserDetailDto anonymize(UUID userId, AnonymizeUserRequest req) {
        rejectRoleTampering(req.getRequestedRole());
        User user = loadUser(userId);
        requireNotSuperAdminTarget(user);
        adminSupport.requireMatchingVersion(user.getVersion(), req.getVersion(), "User");

        if (user.getAnonymizedAt() != null) {
            throw new ConflictException("User account is already anonymized");
        }
        if (req.getConfirmationPhrase() == null || !ANONYMIZE_PHRASE.equals(req.getConfirmationPhrase().trim())) {
            throw new BusinessException("Confirmation phrase must exactly match '" + ANONYMIZE_PHRASE + "'");
        }

        Map<String, Object> before = snapshotUser(user);
        Instant now = clock.instant();
        String shortHex = user.getId().toString().replace("-", "").substring(0, 15);

        user.setFullName("Anonymized User");
        user.setEmail("anonymized-" + user.getId() + "@anonymized.invalid");
        user.setMobile("anon-" + shortHex);
        user.setPasswordHash(passwordEncoder.encode(UUID.randomUUID() + "!An0n"));
        user.setActive(false);
        user.setPostingRestricted(true);
        user.setAnonymizedAt(now);
        user.setFailedLoginAttempts(0);
        user.setLockedUntil(null);
        user.setTokenVersion(user.getTokenVersion() + 1);
        userRepository.saveAndFlush(user);

        refreshTokenService.revokeAllForUser(user.getId());
        userAuthStateService.evict(user.getId());

        int flaggedCount = 0;
        if (user.getRole() == Role.OFFICER) {
            flaggedCount = handleOfficerDeactivationCleanup(user.getId());
        }

        Map<String, Object> after = snapshotUser(user);
        if (flaggedCount > 0) {
            after.put("reassignmentFlaggedCount", flaggedCount);
        }
        String reason = adminSupport.sanitizeNullable(req.getReason());
        auditService.record("ANONYMIZE", "USER", user.getId(), reason, before, after);
        return get(user.getId());
    }

    private User loadUser(UUID userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
    }

    private void requireNotSuperAdminTarget(User target) {
        UserPrincipal actor = accessPolicy.currentUser();
        boolean isSelf = actor != null && Objects.equals(actor.getId(), target.getId());
        if (target.getRole() == Role.ADMIN || isSelf) {
            throw new BusinessException("Super admin account cannot be suspended, restricted, anonymized, or demoted");
        }
    }

    private void rejectRoleTampering(String requestedRole) {
        if (requestedRole != null && !requestedRole.isBlank()) {
            throw new BusinessException("User role cannot be modified via this endpoint");
        }
    }

    private int handleOfficerDeactivationCleanup(UUID userId) {
        Optional<Officer> opt = officerRepository.findByUserId(userId);
        if (opt.isEmpty()) {
            return 0;
        }
        Officer officer = opt.get();
        departmentRepository.findById(officer.getDepartmentId()).ifPresent(dept -> {
            if (Objects.equals(dept.getHeadOfficerId(), officer.getId())) {
                dept.setHeadOfficerId(null);
                departmentRepository.save(dept);
            }
        });
        officer.setActive(false);
        officer.setUpdatedAt(clock.instant());
        officerRepository.saveAndFlush(officer);
        return reassignmentHook.onOfficerDeactivated(officer.getId());
    }

    private void enforceAdminActionRateLimit(String action, int limitPerMin) {
        UserPrincipal actor = accessPolicy.currentUser();
        String actorKey = actor != null ? actor.getId().toString() : "unknown";
        String ip = adminSupport.resolveClientIp();
        rateLimitService.checkWindowLimit(
                "admin:" + action + ":actor:" + actorKey,
                limitPerMin,
                Duration.ofMinutes(1),
                "Too many admin " + action + " requests. Please try again shortly."
        );
        rateLimitService.checkWindowLimit(
                "admin:" + action + ":ip:" + ip,
                limitPerMin * 2,
                Duration.ofMinutes(1),
                "Too many admin " + action + " requests. Please try again shortly."
        );
    }

    private AdminUserSummaryDto toSummaryDto(User u,
                                             Officer o,
                                             Map<UUID, Department> deptMap,
                                             Map<UUID, Ward> wardMap) {
        Department dept = (o != null && o.getDepartmentId() != null) ? deptMap.get(o.getDepartmentId()) : null;
        Ward ward = (o != null && o.getWardId() != null) ? wardMap.get(o.getWardId()) : null;
        return AdminUserSummaryDto.builder()
                .id(u.getId())
                .fullName(u.getFullName())
                .maskedEmail(maskEmailSafe(u.getEmail()))
                .maskedMobile(maskMobileSafe(u.getMobile()))
                .role(u.getRole())
                .status(resolveStatus(u))
                .active(u.isActive())
                .postingRestricted(u.isPostingRestricted())
                .mustChangePassword(u.isMustChangePassword())
                .createdAt(u.getCreatedAt())
                .lastLoginAt(u.getLastLoginAt())
                .version(u.getVersion())
                .officerId(o != null ? o.getId() : null)
                .level(o != null ? o.getLevel() : null)
                .departmentId(dept != null ? dept.getId() : (o != null ? o.getDepartmentId() : null))
                .departmentName(dept != null ? dept.getName() : null)
                .wardId(ward != null ? ward.getId() : (o != null ? o.getWardId() : null))
                .wardNumber(ward != null ? ward.getWardNumber() : null)
                .wardName(ward != null ? ward.getName() : null)
                .designation(o != null ? o.getDesignation() : null)
                .build();
    }

    private Map<UUID, Officer> loadOfficersMap(List<User> users) {
        List<UUID> officerUserIds = users.stream()
                .filter(u -> u.getRole() == Role.OFFICER)
                .map(User::getId)
                .toList();
        if (officerUserIds.isEmpty()) {
            return Map.of();
        }
        return officerRepository.findByUserIdIn(officerUserIds).stream()
                .collect(Collectors.toMap(o -> o.getUser().getId(), Function.identity()));
    }

    private Map<UUID, Department> loadDepartmentsMap(Collection<Officer> officers) {
        Set<UUID> deptIds = officers.stream()
                .map(Officer::getDepartmentId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (deptIds.isEmpty()) {
            return Map.of();
        }
        return departmentRepository.findAllById(deptIds).stream()
                .collect(Collectors.toMap(Department::getId, Function.identity()));
    }

    private Map<UUID, Ward> loadWardsMap(Collection<Officer> officers) {
        Set<UUID> wardIds = officers.stream()
                .map(Officer::getWardId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (wardIds.isEmpty()) {
            return Map.of();
        }
        return wardRepository.findAllById(wardIds).stream()
                .collect(Collectors.toMap(Ward::getId, Function.identity()));
    }

    private UserAccountStatus resolveStatus(User u) {
        if (u.getAnonymizedAt() != null) {
            return UserAccountStatus.ANONYMIZED;
        }
        if (!u.isActive()) {
            return UserAccountStatus.SUSPENDED;
        }
        if (u.isPostingRestricted()) {
            return UserAccountStatus.RESTRICTED;
        }
        return UserAccountStatus.ACTIVE;
    }

    private Map<String, Object> snapshotUser(User u) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("userId", u.getId().toString());
        map.put("role", u.getRole().name());
        map.put("status", resolveStatus(u).name());
        map.put("active", u.isActive());
        map.put("postingRestricted", u.isPostingRestricted());
        map.put("anonymized", u.getAnonymizedAt() != null);
        if (u.getSuspensionReason() != null) {
            map.put("suspensionReason", u.getSuspensionReason());
        }
        if (u.getRestrictionReason() != null) {
            map.put("restrictionReason", u.getRestrictionReason());
        }
        map.put("maskedEmail", maskEmailSafe(u.getEmail()));
        map.put("maskedMobile", maskMobileSafe(u.getMobile()));
        return map;
    }

    public static String maskEmailSafe(String email) {
        if (email == null || email.isBlank()) {
            return null;
        }
        return EmailService.maskEmail(email);
    }

    public static String maskMobileSafe(String mobile) {
        if (mobile == null || mobile.isBlank()) {
            return null;
        }
        String trimmed = mobile.trim();
        if (trimmed.length() <= 4) {
            return "****";
        }
        int prefixLen = trimmed.startsWith("+") ? Math.min(3, trimmed.length() - 2) : 2;
        return trimmed.substring(0, prefixLen) + "*****" + trimmed.substring(trimmed.length() - 2);
    }

    private String escapeLike(String raw) {
        return raw.replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

    private String toMaskedSearchLike(String raw) {
        String escaped = escapeLike(raw);
        return escaped.replaceAll("\\*+", "%");
    }
}
