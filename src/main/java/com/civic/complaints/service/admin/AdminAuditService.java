package com.civic.complaints.service.admin;

import com.civic.complaints.dto.admin.PageResponse;
import com.civic.complaints.dto.admin.SystemAdminDtos.AdminAuditLogDto;
import com.civic.complaints.entity.AdminAuditLog;
import com.civic.complaints.entity.User;
import com.civic.complaints.repository.AdminAuditLogRepository;
import com.civic.complaints.repository.UserRepository;
import com.civic.complaints.security.AccessPolicy;
import com.civic.complaints.security.UserPrincipal;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;

@Service
@RequiredArgsConstructor
public class AdminAuditService {

    private static final Set<String> ALLOWED_SORT_FIELDS = Set.of("createdAt", "action", "entityType");

    private final AdminAuditLogRepository auditLogRepository;
    private final UserRepository userRepository;
    private final AccessPolicy accessPolicy;
    private final AdminSupport adminSupport;

    @Transactional
    public void record(String action,
                       String entityType,
                       UUID entityId,
                       Map<String, Object> beforeState,
                       Map<String, Object> afterState) {
        record(action, entityType, entityId, null, beforeState, afterState);
    }

    @Transactional
    public void record(String action,
                       String entityType,
                       UUID entityId,
                       String reason,
                       Map<String, Object> beforeState,
                       Map<String, Object> afterState) {
        UserPrincipal actor = accessPolicy.currentUser();
        String actorEmail = (actor != null)
                ? userRepository.findById(actor.getId()).map(User::getEmail).orElse("user:" + actor.getId())
                : "system";
        AdminAuditLog entry = AdminAuditLog.builder()
                .actorUserId(actor != null ? actor.getId() : null)
                .actorEmail(actorEmail)
                .action(action)
                .entityType(entityType)
                .entityId(entityId)
                .reason(adminSupport.sanitizeNullable(reason))
                .beforeState(sanitizeAuditMap(beforeState))
                .afterState(sanitizeAuditMap(afterState))
                .ipAddress(adminSupport.resolveClientIp())
                .build();
        auditLogRepository.save(entry);
    }

    @Transactional(readOnly = true)
    public PageResponse<AdminAuditLogDto> search(UUID actorUserId,
                                                 String action,
                                                 String entityType,
                                                 UUID entityId,
                                                 Instant from,
                                                 Instant to,
                                                 int page,
                                                 int size,
                                                 String sortBy,
                                                 String direction) {
        Pageable pageable = adminSupport.buildPageable(page, size, sortBy, direction, ALLOWED_SORT_FIELDS, "createdAt");

        Specification<AdminAuditLog> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (actorUserId != null) {
                predicates.add(cb.equal(root.get("actorUserId"), actorUserId));
            }
            if (action != null && !action.isBlank()) {
                predicates.add(cb.equal(cb.upper(root.get("action")), action.trim().toUpperCase(Locale.ROOT)));
            }
            if (entityType != null && !entityType.isBlank()) {
                predicates.add(cb.equal(cb.upper(root.get("entityType")), entityType.trim().toUpperCase(Locale.ROOT)));
            }
            if (entityId != null) {
                predicates.add(cb.equal(root.get("entityId"), entityId));
            }
            if (from != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("createdAt"), from));
            }
            if (to != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("createdAt"), to));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };

        Page<AdminAuditLogDto> mapped = auditLogRepository.findAll(spec, pageable).map(this::toDto);
        return PageResponse.from(mapped);
    }

    private AdminAuditLogDto toDto(AdminAuditLog log) {
        return AdminAuditLogDto.builder()
                .id(log.getId())
                .actorUserId(log.getActorUserId())
                .actorEmail(log.getActorEmail())
                .action(log.getAction())
                .entityType(log.getEntityType())
                .entityId(log.getEntityId())
                .reason(log.getReason())
                .beforeState(log.getBeforeState())
                .afterState(log.getAfterState())
                .ipAddress(log.getIpAddress())
                .createdAt(log.getCreatedAt())
                .build();
    }

    private Map<String, Object> sanitizeAuditMap(Map<String, Object> state) {
        if (state == null) {
            return null;
        }
        Map<String, Object> safe = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : state.entrySet()) {
            String keyLower = e.getKey().toLowerCase(Locale.ROOT);
            if (!keyLower.equals("passwordresettriggered")
                    && (keyLower.contains("password") || keyLower.contains("secret") || keyLower.contains("token") || keyLower.contains("otp"))) {
                continue;
            }
            safe.put(e.getKey(), e.getValue());
        }
        return safe;
    }
}
