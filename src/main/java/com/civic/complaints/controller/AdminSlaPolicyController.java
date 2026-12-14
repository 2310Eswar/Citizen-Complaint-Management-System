package com.civic.complaints.controller;

import com.civic.complaints.dto.admin.PageResponse;
import com.civic.complaints.dto.admin.SlaPolicyDtos.*;
import com.civic.complaints.entity.PriorityLevel;
import com.civic.complaints.service.admin.SlaPolicyAdminService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/admin/sla-policies")
@RequiredArgsConstructor
@PreAuthorize("@accessPolicy.canManageMasterData()")
@Tag(name = "Admin SLA Policies", description = "Manage category-by-priority SLA resolution and escalation targets")
public class AdminSlaPolicyController {

    private final SlaPolicyAdminService slaPolicyAdminService;

    @GetMapping
    @Operation(summary = "List SLA policies with pagination and category/priority filters")
    public ResponseEntity<PageResponse<SlaPolicyDto>> list(
            @RequestParam(required = false) UUID categoryId,
            @RequestParam(required = false) PriorityLevel priority,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "priority") String sortBy,
            @RequestParam(defaultValue = "asc") String direction) {
        return ResponseEntity.ok(slaPolicyAdminService.list(categoryId, priority, page, size, sortBy, direction));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get SLA policy by ID")
    public ResponseEntity<SlaPolicyDto> get(@PathVariable UUID id) {
        return ResponseEntity.ok(slaPolicyAdminService.get(id));
    }

    @PutMapping("/{id}")
    @Operation(summary = "Update SLA policy bounds (applies only to future SLA windows)")
    public ResponseEntity<SlaPolicyDto> update(
            @PathVariable UUID id,
            @Valid @RequestBody UpdateSlaPolicyRequest request) {
        return ResponseEntity.ok(slaPolicyAdminService.update(id, request));
    }
}
