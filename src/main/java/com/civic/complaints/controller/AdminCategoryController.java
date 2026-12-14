package com.civic.complaints.controller;

import com.civic.complaints.dto.admin.CategoryDtos.*;
import com.civic.complaints.dto.admin.PageResponse;
import com.civic.complaints.dto.admin.VersionedActionRequest;
import com.civic.complaints.service.admin.CategoryAdminService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/admin/categories")
@RequiredArgsConstructor
@PreAuthorize("@accessPolicy.canManageMasterData()")
@Tag(name = "Admin Categories", description = "Admin CRUD for complaint categories and auto-created SLA templates")
public class AdminCategoryController {

    private final CategoryAdminService categoryAdminService;

    @GetMapping
    @Operation(summary = "List complaint categories with pagination, sorting, and filters")
    public ResponseEntity<PageResponse<CategoryDto>> list(
            @RequestParam(required = false) UUID departmentId,
            @RequestParam(required = false) Boolean active,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "name") String sortBy,
            @RequestParam(defaultValue = "asc") String direction) {
        return ResponseEntity.ok(categoryAdminService.list(departmentId, active, search, page, size, sortBy, direction));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get category by ID")
    public ResponseEntity<CategoryDto> get(@PathVariable UUID id) {
        return ResponseEntity.ok(categoryAdminService.get(id));
    }

    @PostMapping
    @Operation(summary = "Create category and auto-generate all 4 SLA policy priority rows")
    public ResponseEntity<CategoryDto> create(@Valid @RequestBody CreateCategoryRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(categoryAdminService.create(request));
    }

    @PutMapping("/{id}")
    @Operation(summary = "Update category name, department, or default priority")
    public ResponseEntity<CategoryDto> update(
            @PathVariable UUID id,
            @Valid @RequestBody UpdateCategoryRequest request) {
        return ResponseEntity.ok(categoryAdminService.update(id, request));
    }

    @PostMapping("/{id}/deactivate")
    @Operation(summary = "Deactivate category if no open complaints remain")
    public ResponseEntity<CategoryDto> deactivate(
            @PathVariable UUID id,
            @Valid @RequestBody VersionedActionRequest request) {
        return ResponseEntity.ok(categoryAdminService.deactivate(id, request.getVersion()));
    }
}
