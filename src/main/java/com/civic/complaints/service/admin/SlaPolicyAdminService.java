package com.civic.complaints.service.admin;

import com.civic.complaints.config.CacheConfig;
import com.civic.complaints.dto.admin.PageResponse;
import com.civic.complaints.dto.admin.SlaPolicyDtos.*;
import com.civic.complaints.entity.Category;
import com.civic.complaints.entity.PriorityLevel;
import com.civic.complaints.entity.SlaPolicy;
import com.civic.complaints.exception.BusinessException;
import com.civic.complaints.exception.ResourceNotFoundException;
import com.civic.complaints.repository.CategoryRepository;
import com.civic.complaints.repository.SlaPolicyRepository;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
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
public class SlaPolicyAdminService {

    private static final Set<String> ALLOWED_SORTS = Set.of("priority", "resolutionHours", "escalationHours", "updatedAt");

    private final SlaPolicyRepository slaPolicyRepository;
    private final CategoryRepository categoryRepository;
    private final AdminAuditService auditService;
    private final AdminSupport adminSupport;

    @Value("${app.sla.min-hours:1}")
    private int minHours;

    @Value("${app.sla.max-resolution-hours:720}")
    private int maxResolutionHours;

    @Value("${app.sla.max-escalation-hours:360}")
    private int maxEscalationHours;

    @Transactional(readOnly = true)
    @Cacheable(cacheNames = CacheConfig.CACHE_SLA_POLICIES, key = "#categoryId.toString()")
    public List<SlaPolicyDto> getPoliciesForCategoryCached(UUID categoryId) {
        return slaPolicyRepository.findByCategoryIdOrderByPriorityAsc(categoryId)
                .stream()
                .map(this::toDto)
                .toList();
    }

    @Transactional(readOnly = true)
    public PageResponse<SlaPolicyDto> list(UUID categoryId, PriorityLevel priority,
                                           int page, int size, String sortBy, String direction) {
        Pageable pageable = adminSupport.buildPageable(page, size, sortBy, direction, ALLOWED_SORTS, "priority");
        Specification<SlaPolicy> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (categoryId != null) {
                predicates.add(cb.equal(root.get("categoryId"), categoryId));
            }
            if (priority != null) {
                predicates.add(cb.equal(root.get("priority"), priority));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        Page<SlaPolicyDto> mapped = slaPolicyRepository.findAll(spec, pageable).map(this::toDto);
        return PageResponse.from(mapped);
    }

    @Transactional(readOnly = true)
    public SlaPolicyDto get(UUID id) {
        SlaPolicy policy = slaPolicyRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("SLA policy not found"));
        return toDto(policy);
    }

    /**
     * Updates SLA resolution/escalation windows. Affects ONLY future complaint SLA
     * calculations; existing running deadlines on open complaints are never altered.
     */
    @Transactional
    @CacheEvict(cacheNames = CacheConfig.CACHE_SLA_POLICIES, allEntries = true)
    public SlaPolicyDto update(UUID id, UpdateSlaPolicyRequest req) {
        SlaPolicy policy = slaPolicyRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("SLA policy not found"));
        adminSupport.requireMatchingVersion(policy.getVersion(), req.getVersion(), "SLA Policy");

        int res = req.getResolutionHours();
        int esc = req.getEscalationHours();
        if (res < minHours || res > maxResolutionHours) {
            throw new BusinessException("resolutionHours must be between " + minHours + " and " + maxResolutionHours);
        }
        if (esc < minHours || esc > maxEscalationHours) {
            throw new BusinessException("escalationHours must be between " + minHours + " and " + maxEscalationHours);
        }
        if (esc > res) {
            throw new BusinessException("escalationHours cannot exceed resolutionHours");
        }

        Map<String, Object> before = snapshot(policy);
        policy.setResolutionHours(res);
        policy.setEscalationHours(esc);

        SlaPolicy saved = slaPolicyRepository.saveAndFlush(policy);
        auditService.record("UPDATE", "SLA_POLICY", saved.getId(), before, snapshot(saved));
        return toDto(saved);
    }

    private SlaPolicyDto toDto(SlaPolicy p) {
        String categoryName = categoryRepository.findById(p.getCategoryId())
                .map(Category::getName)
                .orElse(null);
        return SlaPolicyDto.builder()
                .id(p.getId())
                .categoryId(p.getCategoryId())
                .categoryName(categoryName)
                .priority(p.getPriority())
                .resolutionHours(p.getResolutionHours())
                .escalationHours(p.getEscalationHours())
                .version(p.getVersion())
                .updatedAt(p.getUpdatedAt())
                .build();
    }

    private Map<String, Object> snapshot(SlaPolicy p) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", p.getId().toString());
        map.put("categoryId", p.getCategoryId().toString());
        map.put("priority", p.getPriority().name());
        map.put("resolutionHours", p.getResolutionHours());
        map.put("escalationHours", p.getEscalationHours());
        map.put("version", p.getVersion());
        return map;
    }
}
