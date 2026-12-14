package com.civic.complaints.service.admin;

import com.civic.complaints.dto.admin.OfficerAdminDtos.*;
import com.civic.complaints.dto.admin.PageResponse;
import com.civic.complaints.entity.Department;
import com.civic.complaints.entity.Officer;
import com.civic.complaints.entity.Role;
import com.civic.complaints.entity.User;
import com.civic.complaints.entity.Ward;
import com.civic.complaints.exception.BusinessException;
import com.civic.complaints.exception.ConflictException;
import com.civic.complaints.exception.ResourceNotFoundException;
import com.civic.complaints.repository.DepartmentRepository;
import com.civic.complaints.repository.OfficerRepository;
import com.civic.complaints.repository.UserRepository;
import com.civic.complaints.repository.WardRepository;
import com.civic.complaints.security.RefreshTokenService;
import com.civic.complaints.security.UserAuthStateService;
import com.civic.complaints.service.PasswordPolicyService;
import com.civic.complaints.service.notification.MailEvents;
import com.civic.complaints.service.notification.MailTemplate;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;

@Service
@RequiredArgsConstructor
public class OfficerAdminService {

    private static final Set<String> ALLOWED_SORTS = Set.of("level", "designation", "createdAt", "updatedAt");

    private final OfficerRepository officerRepository;
    private final UserRepository userRepository;
    private final DepartmentRepository departmentRepository;
    private final WardRepository wardRepository;
    private final PasswordPolicyService passwordPolicyService;
    private final PasswordEncoder passwordEncoder;
    private final RefreshTokenService refreshTokenService;
    private final UserAuthStateService userAuthStateService;
    private final OfficerReassignmentHook reassignmentHook;
    private final ApplicationEventPublisher eventPublisher;
    private final AdminAuditService auditService;
    private final AdminSupport adminSupport;

    @Transactional(readOnly = true)
    public PageResponse<OfficerAdminDto> list(UUID departmentId, UUID wardId, Integer level,
                                              Boolean active, String search,
                                              int page, int size, String sortBy, String direction) {
        Pageable pageable = adminSupport.buildPageable(page, size, sortBy, direction, ALLOWED_SORTS, "createdAt");
        Specification<Officer> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            Join<Officer, User> userJoin = root.join("user");
            if (departmentId != null) {
                predicates.add(cb.equal(root.get("departmentId"), departmentId));
            }
            if (wardId != null) {
                predicates.add(cb.equal(root.get("wardId"), wardId));
            }
            if (level != null) {
                predicates.add(cb.equal(root.get("level"), level));
            }
            if (active != null) {
                predicates.add(cb.equal(userJoin.get("isActive"), active));
            }
            if (search != null && !search.isBlank()) {
                String pattern = "%" + search.trim().toLowerCase(Locale.ROOT) + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(userJoin.get("fullName")), pattern),
                        cb.like(cb.lower(cb.coalesce(userJoin.get("email"), "")), pattern),
                        cb.like(cb.lower(root.get("designation")), pattern)
                ));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        Page<OfficerAdminDto> mapped = officerRepository.findAll(spec, pageable).map(this::toDto);
        return PageResponse.from(mapped);
    }

    @Transactional(readOnly = true)
    public OfficerAdminDto get(UUID id) {
        Officer officer = officerRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Officer not found"));
        return toDto(officer);
    }

    @Transactional
    public OfficerAdminDto update(UUID id, UpdateOfficerRequest req) {
        if (req.getRequestedRole() != null && !req.getRequestedRole().isBlank()) {
            throw new BusinessException("Role is not editable on officer update.");
        }
        Officer officer = officerRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Officer not found"));
        adminSupport.requireMatchingVersion(officer.getVersion(), req.getVersion(), "Officer");

        Department dept = departmentRepository.findById(req.getDepartmentId())
                .orElseThrow(() -> new ResourceNotFoundException("Department not found"));
        if (!dept.isActive()) {
            throw new BusinessException("Cannot assign officer to an inactive department");
        }

        if (req.getWardId() != null) {
            Ward ward = wardRepository.findById(req.getWardId())
                    .orElseThrow(() -> new ResourceNotFoundException("Ward not found"));
            if (!ward.isActive()) {
                throw new BusinessException("Cannot assign officer to an inactive ward");
            }
        }
        if (req.getLevel() <= 1 && req.getWardId() == null) {
            throw new BusinessException("Field Officers (Level 0) and Supervisors (Level 1) must be assigned to a ward");
        }
        if (officer.getUser().isActive()
                && Objects.equals(req.getLevel(), 2)
                && officerRepository.existsOtherActiveDeptHead(dept.getId(), officer.getId())) {
            throw new ConflictException("Department already has an active Department Head (Level 2). Use replace-head to change heads.");
        }

        Map<String, Object> before = snapshot(officer);
        officer.setDepartmentId(dept.getId());
        officer.setWardId(req.getWardId());
        officer.setLevel(req.getLevel());
        officer.setDesignation(adminSupport.sanitize(req.getDesignation()));

        // Clear department head assignment if this officer moved departments or lost Level 2 status
        departmentRepository.findById(dept.getId()).ifPresent(d -> {
            if (Objects.equals(d.getHeadOfficerId(), officer.getId()) && !Objects.equals(req.getLevel(), 2)) {
                d.setHeadOfficerId(null);
                departmentRepository.save(d);
            }
        });
        if (!Objects.equals(before.get("departmentId"), dept.getId().toString())) {
            UUID prevDeptId = UUID.fromString(before.get("departmentId").toString());
            departmentRepository.findById(prevDeptId).ifPresent(prevDept -> {
                if (Objects.equals(prevDept.getHeadOfficerId(), officer.getId())) {
                    prevDept.setHeadOfficerId(null);
                    departmentRepository.save(prevDept);
                }
            });
        }

        Officer saved = officerRepository.saveAndFlush(officer);
        auditService.record("UPDATE", "OFFICER", saved.getId(), before, snapshot(saved));
        return toDto(saved);
    }

    @Transactional
    public OfficerAdminDto deactivate(UUID id, Integer version) {
        Officer officer = officerRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Officer not found"));
        adminSupport.requireMatchingVersion(officer.getVersion(), version, "Officer");

        User user = officer.getUser();
        if (user.getRole() == Role.ADMIN) {
            throw new BusinessException("Super admin account cannot be deactivated.");
        }
        if (!user.isActive()) {
            throw new ConflictException("Officer is already inactive");
        }

        Map<String, Object> before = snapshot(officer);
        user.setActive(false);
        user.setTokenVersion(user.getTokenVersion() + 1);
        userRepository.save(user);
        userAuthStateService.evict(user.getId());

        // Clear department head link if set
        departmentRepository.findById(officer.getDepartmentId()).ifPresent(dept -> {
            if (Objects.equals(dept.getHeadOfficerId(), officer.getId())) {
                dept.setHeadOfficerId(null);
                departmentRepository.save(dept);
            }
        });

        refreshTokenService.revokeAllForUser(user.getId());
        int flaggedCount = reassignmentHook.onOfficerDeactivated(officer.getId());

        officer.setActive(false);
        officer.setUpdatedAt(Instant.now());
        Officer saved = officerRepository.saveAndFlush(officer);
        Map<String, Object> after = snapshot(saved);
        after.put("reassignmentFlaggedCount", flaggedCount);
        auditService.record("DEACTIVATE", "OFFICER", saved.getId(), before, after);
        return toDto(saved);
    }

    @Transactional
    public OfficerAdminDto reactivate(UUID id, Integer version) {
        Officer officer = officerRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Officer not found"));
        adminSupport.requireMatchingVersion(officer.getVersion(), version, "Officer");

        User user = officer.getUser();
        if (user.getAnonymizedAt() != null) {
            throw new ConflictException("Anonymized user accounts cannot be reactivated");
        }
        if (user.isActive()) {
            throw new ConflictException("Officer is already active");
        }
        if (Objects.equals(officer.getLevel(), 2)
                && officerRepository.existsOtherActiveDeptHead(officer.getDepartmentId(), officer.getId())) {
            throw new ConflictException("Department already has an active Department Head (Level 2). Use replace-head to swap heads.");
        }

        Map<String, Object> before = snapshot(officer);
        user.setActive(true);
        user.setSuspensionReason(null);
        user.setSuspendedAt(null);
        user.setFailedLoginAttempts(0);
        user.setLockedUntil(null);
        userRepository.saveAndFlush(user);
        userAuthStateService.evict(user.getId());

        officer.setActive(true);
        officer.setUpdatedAt(Instant.now());
        Officer saved = officerRepository.saveAndFlush(officer);
        auditService.record("REACTIVATE", "OFFICER", saved.getId(), before, snapshot(saved));
        return toDto(saved);
    }

    @Transactional
    public OfficerAdminDto resetPassword(UUID id, ResetOfficerPasswordRequest req) {
        Officer officer = officerRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Officer not found"));
        adminSupport.requireMatchingVersion(officer.getVersion(), req.getVersion(), "Officer");

        passwordPolicyService.validate(req.getTemporaryPassword());

        Map<String, Object> before = snapshot(officer);
        User user = officer.getUser();
        user.setPasswordHash(passwordEncoder.encode(req.getTemporaryPassword()));
        user.setMustChangePassword(true);
        user.setFailedLoginAttempts(0);
        user.setLockedUntil(null);
        user.setTokenVersion(user.getTokenVersion() + 1);
        userRepository.save(user);

        refreshTokenService.revokeAllForUser(user.getId());
        userAuthStateService.evict(user.getId());

        officer.setUpdatedAt(Instant.now());
        Officer saved = officerRepository.saveAndFlush(officer);

        String deptName = departmentRepository.findById(officer.getDepartmentId())
                .map(Department::getName)
                .orElse("Municipal Department");

        if (user.getEmail() != null && !user.getEmail().isBlank()) {
            eventPublisher.publishEvent(new MailEvents.NotificationEmailEvent(
                    user.getId(),
                    null,
                    user.getEmail(),
                    user.getPreferredLanguage(),
                    MailTemplate.OFFICER_CREATED,
                    Map.of(
                            "recipientName", user.getFullName(),
                            "roleLabel", deptName,
                            "levelLabel", "Level " + officer.getLevel()
                    )
            ));
        }

        Map<String, Object> after = snapshot(saved);
        after.put("passwordResetTriggered", true);
        auditService.record("RESET_PASSWORD", "OFFICER", saved.getId(), before, after);
        return toDto(saved);
    }

    private OfficerAdminDto toDto(Officer o) {
        User u = o.getUser();
        String deptName = departmentRepository.findById(o.getDepartmentId())
                .map(Department::getName)
                .orElse(null);
        Ward ward = o.getWardId() != null ? wardRepository.findById(o.getWardId()).orElse(null) : null;
        return OfficerAdminDto.builder()
                .id(o.getId())
                .userId(u.getId())
                .fullName(u.getFullName())
                .email(u.getEmail())
                .mobile(u.getMobile())
                .departmentId(o.getDepartmentId())
                .departmentName(deptName)
                .wardId(o.getWardId())
                .wardName(ward != null ? ward.getName() : null)
                .wardNumber(ward != null ? ward.getWardNumber() : null)
                .level(o.getLevel())
                .designation(o.getDesignation())
                .isActive(u.isActive())
                .mustChangePassword(u.isMustChangePassword())
                .version(o.getVersion())
                .createdAt(o.getCreatedAt())
                .updatedAt(o.getUpdatedAt())
                .build();
    }

    private Map<String, Object> snapshot(Officer o) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", o.getId().toString());
        map.put("userId", o.getUser().getId().toString());
        map.put("departmentId", o.getDepartmentId().toString());
        map.put("wardId", o.getWardId() != null ? o.getWardId().toString() : null);
        map.put("level", o.getLevel());
        map.put("designation", o.getDesignation());
        map.put("isActive", o.getUser().isActive());
        map.put("mustChangePassword", o.getUser().isMustChangePassword());
        map.put("version", o.getVersion());
        return map;
    }
}
