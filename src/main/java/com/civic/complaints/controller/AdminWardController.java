package com.civic.complaints.controller;

import com.civic.complaints.dto.admin.PageResponse;
import com.civic.complaints.dto.admin.VersionedActionRequest;
import com.civic.complaints.dto.admin.WardDtos.*;
import com.civic.complaints.service.admin.WardAdminService;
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
@RequestMapping("/api/admin/wards")
@RequiredArgsConstructor
@PreAuthorize("@accessPolicy.canManageMasterData()")
@Tag(name = "Admin Wards", description = "Municipal ward CRUD with PostGIS MultiPolygon (SRID 4326) validation and overlap checks")
public class AdminWardController {

    private final WardAdminService wardAdminService;

    @GetMapping
    @Operation(summary = "List wards with ULB/district filters, pagination, sorting, and simplified GeoJSON previews")
    public ResponseEntity<PageResponse<WardDto>> list(
            @RequestParam(name = "ulb_id", required = false) UUID ulbIdSnake,
            @RequestParam(required = false) UUID ulbId,
            @RequestParam(required = false) String district,
            @RequestParam(name = "source_status", required = false) String sourceStatus,
            @RequestParam(required = false) Boolean active,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(required = false) Integer limit,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "wardNumber") String sortBy,
            @RequestParam(defaultValue = "asc") String direction) {
        UUID effectiveUlbId = ulbId != null ? ulbId : ulbIdSnake;
        String effectiveSearch = (q != null && !q.isBlank()) ? q : search;
        int effectiveSize = (limit != null) ? limit : size;
        return ResponseEntity.ok(wardAdminService.list(
                effectiveUlbId, district, sourceStatus, active, effectiveSearch, page, effectiveSize, sortBy, direction));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get ward by ID with full GeoJSON boundary")
    public ResponseEntity<WardDto> get(@PathVariable UUID id) {
        return ResponseEntity.ok(wardAdminService.get(id));
    }

    @GetMapping("/{id}/boundary")
    @Operation(summary = "Get full unsimplified GeoJSON boundary and spatial bounds for a ward")
    public ResponseEntity<WardBoundaryDto> getBoundary(@PathVariable UUID id) {
        return ResponseEntity.ok(wardAdminService.getBoundary(id));
    }

    @PostMapping
    @Operation(summary = "Create ward with validated GeoJSON MultiPolygon (SRID 4326)")
    public ResponseEntity<WardDto> create(@Valid @RequestBody CreateWardRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(wardAdminService.create(request));
    }

    @PutMapping("/{id}")
    @Operation(summary = "Update ward boundary or metadata (Ward 99 Unassigned is protected)")
    public ResponseEntity<WardDto> update(
            @PathVariable UUID id,
            @Valid @RequestBody UpdateWardRequest request) {
        return ResponseEntity.ok(wardAdminService.update(id, request));
    }

    @PostMapping("/{id}/activate")
    @Operation(summary = "Activate and optionally rename an existing imported ward")
    public ResponseEntity<WardDto> activate(
            @PathVariable UUID id,
            @Valid @RequestBody ActivateWardRequest request) {
        return ResponseEntity.ok(wardAdminService.activate(id, request));
    }

    @PostMapping("/{id}/deactivate")
    @Operation(summary = "Deactivate ward if unprotected and no active officers or open complaints remain")
    public ResponseEntity<WardDto> deactivate(
            @PathVariable UUID id,
            @Valid @RequestBody VersionedActionRequest request) {
        return ResponseEntity.ok(wardAdminService.deactivate(id, request.getVersion()));
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "Delete ward if unprotected and no officers or complaints reference it")
    public ResponseEntity<Void> delete(@PathVariable UUID id) {
        wardAdminService.delete(id);
        return ResponseEntity.noContent().build();
    }
}
