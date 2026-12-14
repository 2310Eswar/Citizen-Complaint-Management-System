package com.civic.complaints.service.admin;

import com.civic.complaints.config.CacheConfig;
import com.civic.complaints.dto.admin.CategoryDtos.*;
import com.civic.complaints.dto.admin.PageResponse;
import com.civic.complaints.entity.Category;
import com.civic.complaints.entity.Department;
import com.civic.complaints.entity.PriorityLevel;
import com.civic.complaints.entity.SlaPolicy;
import com.civic.complaints.exception.BusinessException;
import com.civic.complaints.exception.ConflictException;
import com.civic.complaints.exception.ResourceNotFoundException;
import com.civic.complaints.repository.CategoryRepository;
import com.civic.complaints.repository.DepartmentRepository;
import com.civic.complaints.repository.SlaPolicyRepository;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
@RequiredArgsConstructor
public class CategoryAdminService {

    private static final Set<String> ALLOWED_SORTS = Set.of("name", "defaultPriority", "createdAt", "updatedAt");

    private final CategoryRepository categoryRepository;
    private final DepartmentRepository departmentRepository;
    private final SlaPolicyRepository slaPolicyRepository;
    private final AdminAuditService auditService;
    private final AdminSupport adminSupport;

    @Transactional(readOnly = true)
    @Cacheable(cacheNames = CacheConfig.CACHE_ACTIVE_CATEGORIES, key = "#departmentId != null ? #departmentId.toString() : 'ALL'")
    public List<CategoryDto> listActiveCached(UUID departmentId) {
        List<Category> rows = (departmentId != null)
                ? categoryRepository.findByIsActiveTrueAndDepartmentIdOrderByNameAsc(departmentId)
                : categoryRepository.findByIsActiveTrueOrderByNameAsc();
        return rows.stream().map(this::toDto).toList();
    }

    @Transactional(readOnly = true)
    public PageResponse<CategoryDto> list(UUID departmentId, Boolean active, String search,
                                          int page, int size, String sortBy, String direction) {
        Pageable pageable = adminSupport.buildPageable(page, size, sortBy, direction, ALLOWED_SORTS, "name");
        Specification<Category> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (departmentId != null) {
                predicates.add(cb.equal(root.get("departmentId"), departmentId));
            }
            if (active != null) {
                predicates.add(cb.equal(root.get("isActive"), active));
            }
            if (search != null && !search.isBlank()) {
                predicates.add(cb.like(cb.lower(root.get("name")), "%" + search.trim().toLowerCase(Locale.ROOT) + "%"));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        Page<CategoryDto> mapped = categoryRepository.findAll(spec, pageable).map(this::toDto);
        return PageResponse.from(mapped);
    }

    @Transactional(readOnly = true)
    public CategoryDto get(UUID id) {
        Category cat = categoryRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Category not found"));
        return toDto(cat);
    }

    @Transactional
    @CacheEvict(cacheNames = {CacheConfig.CACHE_ACTIVE_CATEGORIES, CacheConfig.CACHE_SLA_POLICIES}, allEntries = true)
    public CategoryDto create(CreateCategoryRequest req) {
        Department dept = departmentRepository.findById(req.getDepartmentId())
                .orElseThrow(() -> new ResourceNotFoundException("Department not found"));
        if (!dept.isActive()) {
            throw new BusinessException("Cannot create category under an inactive department");
        }

        String name = adminSupport.sanitize(req.getName());
        if (categoryRepository.existsByDepartmentIdAndNameIgnoreCase(dept.getId(), name)) {
            throw new ConflictException("Category name already exists in department: " + name);
        }

        Category saved = categoryRepository.save(Category.builder()
                .departmentId(dept.getId())
                .name(name)
                .defaultPriority(req.getDefaultPriority())
                .isActive(true)
                .build());

        // Auto-create SLA policy rows for all four priorities from default template
        List<SlaPolicy> policies = List.of(
                SlaPolicy.builder().categoryId(saved.getId()).priority(PriorityLevel.CRITICAL).resolutionHours(12).escalationHours(6).build(),
                SlaPolicy.builder().categoryId(saved.getId()).priority(PriorityLevel.HIGH).resolutionHours(24).escalationHours(12).build(),
                SlaPolicy.builder().categoryId(saved.getId()).priority(PriorityLevel.MEDIUM).resolutionHours(48).escalationHours(24).build(),
                SlaPolicy.builder().categoryId(saved.getId()).priority(PriorityLevel.LOW).resolutionHours(72).escalationHours(36).build()
        );
        slaPolicyRepository.saveAll(policies);

        auditService.record("CREATE", "CATEGORY", saved.getId(), null, snapshot(saved));
        return toDto(saved);
    }

    @Transactional
    @CacheEvict(cacheNames = {CacheConfig.CACHE_ACTIVE_CATEGORIES, CacheConfig.CACHE_SLA_POLICIES}, allEntries = true)
    public CategoryDto update(UUID id, UpdateCategoryRequest req) {
        Category cat = categoryRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Category not found"));
        adminSupport.requireMatchingVersion(cat.getVersion(), req.getVersion(), "Category");

        Department dept = departmentRepository.findById(req.getDepartmentId())
                .orElseThrow(() -> new ResourceNotFoundException("Department not found"));
        if (!dept.isActive()) {
            throw new BusinessException("Cannot move category to an inactive department");
        }

        String name = adminSupport.sanitize(req.getName());
        if (categoryRepository.existsByDepartmentIdAndNameIgnoreCaseAndIdNot(dept.getId(), name, id)) {
            throw new ConflictException("Category name already exists in department: " + name);
        }

        Map<String, Object> before = snapshot(cat);
        cat.setDepartmentId(dept.getId());
        cat.setName(name);
        cat.setDefaultPriority(req.getDefaultPriority());

        Category saved = categoryRepository.saveAndFlush(cat);
        auditService.record("UPDATE", "CATEGORY", saved.getId(), before, snapshot(saved));
        return toDto(saved);
    }

    @Transactional
    @CacheEvict(cacheNames = {CacheConfig.CACHE_ACTIVE_CATEGORIES, CacheConfig.CACHE_SLA_POLICIES}, allEntries = true)
    public CategoryDto deactivate(UUID id, Integer version) {
        Category cat = categoryRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Category not found"));
        adminSupport.requireMatchingVersion(cat.getVersion(), version, "Category");

        if (!cat.isActive()) {
            throw new ConflictException("Category is already inactive");
        }

        long openComplaints = categoryRepository.countOpenComplaints(id);
        if (openComplaints > 0) {
            throw new ConflictException(String.format(
                    "Cannot deactivate category: %d open complaint(s) remain", openComplaints
            ));
        }

        Map<String, Object> before = snapshot(cat);
        cat.setActive(false);
        Category saved = categoryRepository.saveAndFlush(cat);
        auditService.record("DEACTIVATE", "CATEGORY", saved.getId(), before, snapshot(saved));
        return toDto(saved);
    }

    private CategoryDto toDto(Category c) {
        String deptName = departmentRepository.findById(c.getDepartmentId())
                .map(Department::getName)
                .orElse(null);
        return CategoryDto.builder()
                .id(c.getId())
                .departmentId(c.getDepartmentId())
                .departmentName(deptName)
                .name(c.getName())
                .defaultPriority(c.getDefaultPriority())
                .isActive(c.isActive())
                .version(c.getVersion())
                .createdAt(c.getCreatedAt())
                .updatedAt(c.getUpdatedAt())
                .build();
    }

    private Map<String, Object> snapshot(Category c) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", c.getId().toString());
        map.put("departmentId", c.getDepartmentId().toString());
        map.put("name", c.getName());
        map.put("defaultPriority", c.getDefaultPriority().name());
        map.put("isActive", c.isActive());
        map.put("version", c.getVersion());
        return map;
    }
}
