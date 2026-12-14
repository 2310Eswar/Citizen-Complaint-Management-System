package com.civic.complaints.controller;

import com.civic.complaints.dto.admin.DepartmentDtos.*;
import com.civic.complaints.dto.admin.PageResponse;
import com.civic.complaints.dto.admin.VersionedActionRequest;
import com.civic.complaints.service.admin.DepartmentAdminService;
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
@RequestMapping("/api/admin/departments")
@RequiredArgsConstructor
@PreAuthorize("@accessPolicy.canManageMasterData()")
@Tag(name = "Admin Departments", description = "CRUD and head assignment for municipal departments")
public class AdminDepartmentController {

    private final DepartmentAdminService departmentAdminService;

    @GetMapping
    @Operation(summary = "List departments with pagination, sorting, and filters")
    public ResponseEntity<PageResponse<DepartmentDto>> list(
            @RequestParam(required = false) Boolean active,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "name") String sortBy,
            @RequestParam(defaultValue = "asc") String direction) {
        return ResponseEntity.ok(departmentAdminService.list(active, search, page, size, sortBy, direction));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get department by ID")
    public ResponseEntity<DepartmentDto> get(@PathVariable UUID id) {
        return ResponseEntity.ok(departmentAdminService.get(id));
    }

    @PostMapping
    @Operation(summary = "Create a new department")
    public ResponseEntity<DepartmentDto> create(@Valid @RequestBody CreateDepartmentRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(departmentAdminService.create(request));
    }

    @PutMapping("/{id}")
    @Operation(summary = "Update department details and optionally assign an active Level 2 head officer")
    public ResponseEntity<DepartmentDto> update(
            @PathVariable UUID id,
            @Valid @RequestBody UpdateDepartmentRequest request) {
        return ResponseEntity.ok(departmentAdminService.update(id, request));
    }

    @PostMapping("/{id}/replace-head")
    @Operation(summary = "Atomically replace the active Department Head (deactivates old head, activates new head, revokes old head sessions)")
    public ResponseEntity<DepartmentDto> replaceHead(
            @PathVariable UUID id,
            @Valid @RequestBody ReplaceDepartmentHeadRequest request) {
        return ResponseEntity.ok(departmentAdminService.replaceHead(id, request));
    }

    @PostMapping("/{id}/deactivate")
    @Operation(summary = "Deactivate department if no active officers or open complaints remain")
    public ResponseEntity<DepartmentDto> deactivate(
            @PathVariable UUID id,
            @Valid @RequestBody VersionedActionRequest request) {
        return ResponseEntity.ok(departmentAdminService.deactivate(id, request.getVersion()));
    }
}
