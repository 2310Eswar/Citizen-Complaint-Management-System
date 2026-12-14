package com.civic.complaints.controller;

import com.civic.complaints.dto.admin.AdminUserDtos.*;
import com.civic.complaints.dto.admin.PageResponse;
import com.civic.complaints.entity.Role;
import com.civic.complaints.service.admin.UserAdminService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/admin/users")
@RequiredArgsConstructor
@PreAuthorize("@accessPolicy.canManageUsers()")
@Tag(name = "Admin User Management", description = "Super-admin management for citizen and officer accounts")
public class AdminUserController {

    private final UserAdminService userAdminService;

    @GetMapping
    @Operation(summary = "List citizens and officers with masked contacts, filters, search, and pagination")
    public ResponseEntity<PageResponse<AdminUserSummaryDto>> list(
            @RequestParam(required = false) Role role,
            @RequestParam(required = false) Integer level,
            @RequestParam(required = false) UserAccountStatus status,
            @RequestParam(required = false) UUID departmentId,
            @RequestParam(required = false) UUID wardId,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "createdAt") String sortBy,
            @RequestParam(defaultValue = "desc") String direction) {
        return ResponseEntity.ok(userAdminService.list(
                role, level, status, departmentId, wardId, search, page, size, sortBy, direction));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get user detail with masked contact, officer metadata, and aggregate complaint counts")
    public ResponseEntity<AdminUserDetailDto> get(@PathVariable UUID id) {
        return ResponseEntity.ok(userAdminService.get(id));
    }

    @PostMapping("/{id}/reveal-contact")
    @Operation(summary = "Reveal full email and mobile for a user (reason required, rate-limited, audit-logged)")
    public ResponseEntity<RevealedContactDto> revealContact(
            @PathVariable UUID id,
            @Valid @RequestBody ReasonedUserActionRequest request) {
        return ResponseEntity.ok(userAdminService.revealContact(id, request));
    }

    @PostMapping("/{id}/suspend")
    @Operation(summary = "Suspend a user, revoke refresh tokens, and invalidate active access tokens immediately")
    public ResponseEntity<AdminUserDetailDto> suspend(
            @PathVariable UUID id,
            @Valid @RequestBody ReasonedUserActionRequest request) {
        return ResponseEntity.ok(userAdminService.suspend(id, request));
    }

    @PostMapping("/{id}/reactivate")
    @Operation(summary = "Reactivate a suspended user account")
    public ResponseEntity<AdminUserDetailDto> reactivate(
            @PathVariable UUID id,
            @Valid @RequestBody VersionedUserActionRequest request) {
        return ResponseEntity.ok(userAdminService.reactivate(id, request));
    }

    @PostMapping("/{id}/restrict-posting")
    @Operation(summary = "Prevent a citizen from submitting new complaints while keeping login and tracking")
    public ResponseEntity<AdminUserDetailDto> restrictPosting(
            @PathVariable UUID id,
            @Valid @RequestBody ReasonedUserActionRequest request) {
        return ResponseEntity.ok(userAdminService.restrictPosting(id, request));
    }

    @PostMapping("/{id}/allow-posting")
    @Operation(summary = "Lift complaint posting restriction for a citizen")
    public ResponseEntity<AdminUserDetailDto> allowPosting(
            @PathVariable UUID id,
            @Valid @RequestBody VersionedUserActionRequest request) {
        return ResponseEntity.ok(userAdminService.allowPosting(id, request));
    }

    @PostMapping("/{id}/send-password-reset")
    @Operation(summary = "Send password reset OTP to a citizen (super admin never sets or views citizen passwords)")
    public ResponseEntity<AdminUserDetailDto> sendPasswordReset(
            @PathVariable UUID id,
            @Valid @RequestBody VersionedUserActionRequest request) {
        return ResponseEntity.ok(userAdminService.sendPasswordReset(id, request));
    }

    @PostMapping("/{id}/anonymize")
    @Operation(summary = "Irreversibly anonymize PII, revoke sessions, and keep complaints as public records")
    public ResponseEntity<AdminUserDetailDto> anonymize(
            @PathVariable UUID id,
            @Valid @RequestBody AnonymizeUserRequest request) {
        return ResponseEntity.ok(userAdminService.anonymize(id, request));
    }
}
