package com.civic.complaints.service.admin;

import com.civic.complaints.config.CacheConfig;
import com.civic.complaints.dto.admin.DepartmentDtos.*;
import com.civic.complaints.dto.admin.PageResponse;
import com.civic.complaints.entity.Department;
import com.civic.complaints.entity.Officer;
import com.civic.complaints.entity.Role;
import com.civic.complaints.entity.User;
import com.civic.complaints.exception.BusinessException;
import com.civic.complaints.exception.ConflictException;
import com.civic.complaints.exception.ResourceNotFoundException;
import com.civic.complaints.repository.DepartmentRepository;
import com.civic.complaints.repository.OfficerRepository;
import com.civic.complaints.repository.UserRepository;
import com.civic.complaints.security.RefreshTokenService;
import com.civic.complaints.security.UserAuthStateService;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;

@Service
@RequiredArgsConstructor
public class DepartmentAdminService {

    private static final Set<String> ALLOWED_SORTS = Set.of("name", "code", "createdAt", "updatedAt");

    private final DepartmentRepository departmentRepository;
    private final OfficerRepository officerRepository;
    private final UserRepository userRepository;
    private final RefreshTokenService refreshTokenService;
    private final UserAuthStateService userAuthStateService;
    private final OfficerReassignmentHook reassignmentHook;
    private final AdminAuditService auditService;
    private final AdminSupport adminSupport;

    @Transactional(readOnly = true)
    public PageResponse<DepartmentDto> list(Boolean active, String search, int page, int size, String sortBy, String direction) {
        Pageable pageable = adminSupport.buildPageable(page, size, sortBy, direction, ALLOWED_SORTS, "name");
        Specification<Department> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (active != null) {
                predicates.add(cb.equal(root.get("isActive"), active));
            }
            if (search != null && !search.isBlank()) {
                String pattern = "%" + search.trim().toLowerCase(Locale.ROOT) + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("name")), pattern),
                        cb.like(cb.lower(root.get("code")), pattern)
                ));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        Page<DepartmentDto> mapped = departmentRepository.findAll(spec, pageable).map(this::toDto);
        return PageResponse.from(mapped);
    }

    @Transactional(readOnly = true)
    public DepartmentDto get(UUID id) {
        Department dept = departmentRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Department not found"));
        return toDto(dept);
    }

    @Transactional
    @CacheEvict(cacheNames = CacheConfig.CACHE_ACTIVE_CATEGORIES, allEntries = true)
    public DepartmentDto create(CreateDepartmentRequest req) {
        String name = adminSupport.sanitize(req.getName());
        String code = adminSupport.sanitize(req.getCode()).toUpperCase(Locale.ROOT);
        String email = adminSupport.sanitizeNullable(req.getContactEmail());

        if (departmentRepository.existsByNameIgnoreCase(name)) {
            throw new ConflictException("Department name already exists: " + name);
        }
        if (departmentRepository.existsByCodeIgnoreCase(code)) {
            throw new ConflictException("Department code already exists: " + code);
        }

        Department saved = departmentRepository.save(Department.builder()
                .name(name)
                .code(code)
                .contactEmail(email != null ? email.toLowerCase(Locale.ROOT) : null)
                .isActive(true)
                .build());

        auditService.record("CREATE", "DEPARTMENT", saved.getId(), null, snapshot(saved));
        return toDto(saved);
    }

    @Transactional
    @CacheEvict(cacheNames = CacheConfig.CACHE_ACTIVE_CATEGORIES, allEntries = true)
    public DepartmentDto update(UUID id, UpdateDepartmentRequest req) {
        Department dept = departmentRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Department not found"));
        adminSupport.requireMatchingVersion(dept.getVersion(), req.getVersion(), "Department");

        Map<String, Object> before = snapshot(dept);
        String name = adminSupport.sanitize(req.getName());
        String code = adminSupport.sanitize(req.getCode()).toUpperCase(Locale.ROOT);
        String email = adminSupport.sanitizeNullable(req.getContactEmail());

        if (departmentRepository.existsByNameIgnoreCaseAndIdNot(name, id)) {
            throw new ConflictException("Department name already exists: " + name);
        }
        if (departmentRepository.existsByCodeIgnoreCaseAndIdNot(code, id)) {
            throw new ConflictException("Department code already exists: " + code);
        }

        UUID headId = req.getHeadOfficerId();
        if (headId != null) {
            Officer head = officerRepository.findById(headId)
                    .orElseThrow(() -> new ResourceNotFoundException("Head officer not found"));
            if (!head.getUser().isActive() || !head.isActive()) {
                throw new BusinessException("Head officer must be an active officer account");
            }
            if (!Objects.equals(head.getLevel(), 2)) {
                throw new BusinessException("Department head must be a Level 2 officer");
            }
            if (!Objects.equals(head.getDepartmentId(), dept.getId())) {
                throw new BusinessException("Department head must belong to the same department");
            }
        }

        dept.setName(name);
        dept.setCode(code);
        dept.setContactEmail(email != null ? email.toLowerCase(Locale.ROOT) : null);
        dept.setHeadOfficerId(headId);

        Department saved = departmentRepository.saveAndFlush(dept);
        auditService.record("UPDATE", "DEPARTMENT", saved.getId(), before, snapshot(saved));
        return toDto(saved);
    }

    @Transactional
    @CacheEvict(cacheNames = CacheConfig.CACHE_ACTIVE_CATEGORIES, allEntries = true)
    public DepartmentDto replaceHead(UUID departmentId, ReplaceDepartmentHeadRequest req) {
        Department dept = departmentRepository.findById(departmentId)
                .orElseThrow(() -> new ResourceNotFoundException("Department not found"));
        adminSupport.requireMatchingVersion(dept.getVersion(), req.getVersion(), "Department");
        if (!dept.isActive()) {
            throw new ConflictException("Cannot replace head on an inactive department");
        }

        Officer newHead = officerRepository.findById(req.getNewHeadOfficerId())
                .orElseThrow(() -> new ResourceNotFoundException("Replacement head officer not found"));
        if (!Objects.equals(newHead.getDepartmentId(), departmentId)) {
            throw new BusinessException("Replacement department head must belong to the same department");
        }
        User newUser = newHead.getUser();
        if (newUser.getRole() == Role.ADMIN) {
            throw new BusinessException("Super admin account cannot be assigned as a department head");
        }
        if (newUser.getAnonymizedAt() != null) {
            throw new ConflictException("Anonymized officer account cannot be assigned as department head");
        }

        List<Officer> existingActiveHeads = officerRepository.findActiveByDepartmentAndLevel(departmentId, 2);
        boolean alreadyActiveSoleHead = existingActiveHeads.size() == 1
                && Objects.equals(existingActiveHeads.get(0).getId(), newHead.getId())
                && Objects.equals(newHead.getLevel(), 2)
                && newUser.isActive()
                && Objects.equals(dept.getHeadOfficerId(), newHead.getId());
        if (alreadyActiveSoleHead) {
            throw new ConflictException("Officer is already the active head of this department");
        }

        Map<String, Object> before = snapshot(dept);
        List<String> deactivatedHeadIds = new ArrayList<>();
        for (Officer oldHead : existingActiveHeads) {
            if (Objects.equals(oldHead.getId(), newHead.getId())) {
                continue;
            }
            User oldUser = oldHead.getUser();
            oldUser.setActive(false);
            oldUser.setTokenVersion(oldUser.getTokenVersion() + 1);
            userRepository.saveAndFlush(oldUser);
            refreshTokenService.revokeAllForUser(oldUser.getId());
            userAuthStateService.evict(oldUser.getId());

            oldHead.setActive(false);
            oldHead.setUpdatedAt(Instant.now());
            officerRepository.saveAndFlush(oldHead);
            reassignmentHook.onOfficerDeactivated(oldHead.getId());
            deactivatedHeadIds.add(oldHead.getId().toString());
        }

        Integer previousLevel = newHead.getLevel();
        newUser.setActive(true);
        newUser.setSuspensionReason(null);
        newUser.setSuspendedAt(null);
        newUser.setFailedLoginAttempts(0);
        newUser.setLockedUntil(null);
        newUser.setTokenVersion(newUser.getTokenVersion() + 1);
        userRepository.saveAndFlush(newUser);
        userAuthStateService.evict(newUser.getId());

        newHead.setActive(true);
        newHead.setLevel(2);
        newHead.setWardId(null);
        newHead.setUpdatedAt(Instant.now());
        officerRepository.saveAndFlush(newHead);

        dept.setHeadOfficerId(newHead.getId());
        Department saved = departmentRepository.saveAndFlush(dept);

        Map<String, Object> after = snapshot(saved);
        after.put("newHeadOfficerId", newHead.getId().toString());
        after.put("previousNewHeadLevel", previousLevel);
        after.put("deactivatedHeadOfficerIds", deactivatedHeadIds);
        String reason = adminSupport.sanitizeNullable(req.getReason());
        auditService.record(
                "REPLACE_HEAD",
                "DEPARTMENT",
                saved.getId(),
                reason != null ? reason : "Replaced department head",
                before,
                after
        );
        return toDto(saved);
    }

    @Transactional
    @CacheEvict(cacheNames = CacheConfig.CACHE_ACTIVE_CATEGORIES, allEntries = true)
    public DepartmentDto deactivate(UUID id, Integer version) {
        Department dept = departmentRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Department not found"));
        adminSupport.requireMatchingVersion(dept.getVersion(), version, "Department");

        if (!dept.isActive()) {
            throw new ConflictException("Department is already inactive");
        }

        long activeOfficers = departmentRepository.countActiveOfficers(id);
        long openComplaints = departmentRepository.countOpenComplaints(id);
        if (activeOfficers > 0 || openComplaints > 0) {
            throw new ConflictException(String.format(
                    "Cannot deactivate department: %d active officer(s) and %d open complaint(s) remain",
                    activeOfficers, openComplaints
            ));
        }

        Map<String, Object> before = snapshot(dept);
        dept.setActive(false);
        dept.setHeadOfficerId(null);
        Department saved = departmentRepository.saveAndFlush(dept);
        auditService.record("DEACTIVATE", "DEPARTMENT", saved.getId(), before, snapshot(saved));
        return toDto(saved);
    }

    private DepartmentDto toDto(Department d) {
        String headName = null;
        if (d.getHeadOfficerId() != null) {
            headName = officerRepository.findById(d.getHeadOfficerId())
                    .map(o -> o.getUser().getFullName())
                    .orElse(null);
        }
        return DepartmentDto.builder()
                .id(d.getId())
                .name(d.getName())
                .code(d.getCode())
                .headOfficerId(d.getHeadOfficerId())
                .headOfficerName(headName)
                .contactEmail(d.getContactEmail())
                .isActive(d.isActive())
                .version(d.getVersion())
                .createdAt(d.getCreatedAt())
                .updatedAt(d.getUpdatedAt())
                .build();
    }

    private Map<String, Object> snapshot(Department d) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", d.getId().toString());
        map.put("name", d.getName());
        map.put("code", d.getCode());
        map.put("headOfficerId", d.getHeadOfficerId() != null ? d.getHeadOfficerId().toString() : null);
        map.put("contactEmail", d.getContactEmail());
        map.put("isActive", d.isActive());
        map.put("version", d.getVersion());
        return map;
    }
}
