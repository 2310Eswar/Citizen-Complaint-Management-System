package com.civic.complaints.controller;

import com.civic.complaints.dto.admin.OfficerAdminDtos.*;
import com.civic.complaints.dto.admin.PageResponse;
import com.civic.complaints.dto.admin.VersionedActionRequest;
import com.civic.complaints.dto.auth.CreateOfficerRequest;
import com.civic.complaints.dto.auth.UserProfileDto;
import com.civic.complaints.service.AuthService;
import com.civic.complaints.service.admin.OfficerAdminService;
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
@RequestMapping("/api/admin")
@RequiredArgsConstructor
@Tag(name = "Admin Management", description = "Admin-only officer provisioning and lifecycle operations")
public class AdminController {

    private final AuthService authService;
    private final OfficerAdminService officerAdminService;

    @PostMapping("/officers")
    @PreAuthorize("@accessPolicy.canManageMasterData()")
    @Operation(summary = "Create a new department officer account (Admin only, forces password change on first login)")
    public ResponseEntity<UserProfileDto> createOfficer(@Valid @RequestBody CreateOfficerRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(authService.createOfficer(request));
    }

    @GetMapping("/officers")
    @PreAuthorize("@accessPolicy.canManageMasterData()")
    @Operation(summary = "List officers with pagination, sorting, and department/ward/level/active/search filters")
    public ResponseEntity<PageResponse<OfficerAdminDto>> listOfficers(
            @RequestParam(required = false) UUID departmentId,
            @RequestParam(required = false) UUID wardId,
            @RequestParam(required = false) Integer level,
            @RequestParam(required = false) Boolean active,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "createdAt") String sortBy,
            @RequestParam(defaultValue = "desc") String direction) {
        return ResponseEntity.ok(officerAdminService.list(
                departmentId, wardId, level, active, search, page, size, sortBy, direction));
    }

    @GetMapping("/officers/{id}")
    @PreAuthorize("@accessPolicy.canManageMasterData()")
    @Operation(summary = "Get officer profile by officer ID")
    public ResponseEntity<OfficerAdminDto> getOfficer(@PathVariable UUID id) {
        return ResponseEntity.ok(officerAdminService.get(id));
    }

    @PutMapping("/officers/{id}")
    @PreAuthorize("@accessPolicy.canManageMasterData()")
    @Operation(summary = "Update officer department, ward, level, and designation")
    public ResponseEntity<OfficerAdminDto> updateOfficer(
            @PathVariable UUID id,
            @Valid @RequestBody UpdateOfficerRequest request) {
        return ResponseEntity.ok(officerAdminService.update(id, request));
    }

    @PostMapping("/officers/{id}/deactivate")
    @PreAuthorize("@accessPolicy.canManageMasterData()")
    @Operation(summary = "Deactivate officer, revoke active sessions, and flag open complaints for reassignment")
    public ResponseEntity<OfficerAdminDto> deactivateOfficer(
            @PathVariable UUID id,
            @Valid @RequestBody VersionedActionRequest request) {
        return ResponseEntity.ok(officerAdminService.deactivate(id, request.getVersion()));
    }

    @PostMapping("/officers/{id}/reactivate")
    @PreAuthorize("@accessPolicy.canManageMasterData()")
    @Operation(summary = "Reactivate a previously deactivated officer account")
    public ResponseEntity<OfficerAdminDto> reactivateOfficer(
            @PathVariable UUID id,
            @Valid @RequestBody VersionedActionRequest request) {
        return ResponseEntity.ok(officerAdminService.reactivate(id, request.getVersion()));
    }

    @PostMapping("/officers/{id}/reset-password")
    @PreAuthorize("@accessPolicy.canManageMasterData()")
    @Operation(summary = "Reset officer password with forced change, email notification, and session revocation")
    public ResponseEntity<OfficerAdminDto> resetOfficerPassword(
            @PathVariable UUID id,
            @Valid @RequestBody ResetOfficerPasswordRequest request) {
        return ResponseEntity.ok(officerAdminService.resetPassword(id, request));
    }
}
