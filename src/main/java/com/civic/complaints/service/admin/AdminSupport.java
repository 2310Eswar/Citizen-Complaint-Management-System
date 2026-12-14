package com.civic.complaints.service.admin;

import com.civic.complaints.exception.BusinessException;
import com.civic.complaints.exception.ConflictException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Objects;
import java.util.Set;

@Component
public class AdminSupport {

    @Value("${app.pagination.max-page-size:50}")
    private int maxPageSize;

    public String sanitize(String value) {
        if (value == null) {
            return null;
        }
        String cleaned = value
                .replaceAll("[\\p{Cntrl}]", " ")
                .trim()
                .replaceAll("\\s{2,}", " ");
        return cleaned;
    }

    public String sanitizeNullable(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return sanitize(value);
    }

    public void requireMatchingVersion(Integer currentVersion, Integer requestedVersion, String entityName) {
        if (requestedVersion == null) {
            throw new BusinessException("Version is required for optimistic locking");
        }
        if (!Objects.equals(currentVersion, requestedVersion)) {
            throw new ConflictException(entityName + " was updated by another user. Expected version "
                    + currentVersion + " but received " + requestedVersion + ".");
        }
    }

    public Pageable buildPageable(int page, int size, String sortBy, String direction,
                                  Set<String> allowedSortFields, String defaultSortField) {
        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(1, size), maxPageSize);
        String field = (sortBy != null && allowedSortFields.contains(sortBy)) ? sortBy : defaultSortField;
        Sort.Direction dir = "desc".equalsIgnoreCase(direction) ? Sort.Direction.DESC : Sort.Direction.ASC;
        return PageRequest.of(safePage, safeSize, Sort.by(dir, field));
    }

    public String resolveClientIp() {
        var attrs = RequestContextHolder.getRequestAttributes();
        if (attrs instanceof ServletRequestAttributes servletAttrs) {
            HttpServletRequest req = servletAttrs.getRequest();
            String forwarded = req.getHeader("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                return sanitize(forwarded.split(",")[0]);
            }
            return req.getRemoteAddr();
        }
        return "internal";
    }
}
