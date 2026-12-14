package com.civic.complaints.integration;

import com.civic.complaints.dto.auth.GenericMessageResponse;
import com.civic.complaints.entity.Officer;
import com.civic.complaints.repository.OfficerRepository;
import com.civic.complaints.security.AccessPolicy;
import com.civic.complaints.security.UserPrincipal;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Test-only controller active solely under the 'test' profile for verifying
 * AccessPolicy role and officer-level matrix enforcement prior to Phase 3-5 domain controllers.
 */
@RestController
@Profile("test")
@RequiredArgsConstructor
public class TestRbacProbeController {

    private final AccessPolicy accessPolicy;
    private final OfficerRepository officerRepository;

    @GetMapping("/api/admin/status")
    @PreAuthorize("@accessPolicy.isAdmin()")
    public ResponseEntity<GenericMessageResponse> adminStatus() {
        return ResponseEntity.ok(new GenericMessageResponse("Admin access granted"));
    }

    @GetMapping("/api/officer/queue-access")
    @PreAuthorize("@accessPolicy.isOfficer()")
    public ResponseEntity<GenericMessageResponse> officerQueueAccess() {
        return ResponseEntity.ok(new GenericMessageResponse("Officer queue access granted"));
    }

    @GetMapping("/api/officer/scope/dept/{deptId}/ward/{wardId}")
    @PreAuthorize("@accessPolicy.canAccessComplaint(null, #deptId, #wardId)")
    public ResponseEntity<GenericMessageResponse> checkWardScope(@PathVariable UUID deptId,
                                                                 @PathVariable UUID wardId) {
        return ResponseEntity.ok(new GenericMessageResponse("Scoped access granted"));
    }

    @GetMapping("/api/officer/scope/assigned/{officerId}/dept/{deptId}/ward/{wardId}")
    @PreAuthorize("@accessPolicy.isOfficer()")
    public ResponseEntity<GenericMessageResponse> checkAssignedScope(@PathVariable UUID officerId,
                                                                     @PathVariable UUID deptId,
                                                                     @PathVariable UUID wardId,
                                                                     @AuthenticationPrincipal UserPrincipal principal) {
        UUID currentOfficerId = officerRepository.findByUserId(principal.getId())
                .map(Officer::getId)
                .orElse(null);
        if (!accessPolicy.canAccessComplaint(null, deptId, wardId, officerId, currentOfficerId)) {
            throw new AccessDeniedException("Assigned scope denied");
        }
        return ResponseEntity.ok(new GenericMessageResponse("Assigned scope granted"));
    }

    @GetMapping("/api/officer/supervisor-plus")
    @PreAuthorize("@accessPolicy.hasOfficerMinLevel(1)")
    public ResponseEntity<GenericMessageResponse> supervisorAccess() {
        return ResponseEntity.ok(new GenericMessageResponse("Supervisor+ access granted"));
    }

    @GetMapping("/api/officer/commissioner-only")
    @PreAuthorize("@accessPolicy.isCommissionerOrAdmin()")
    public ResponseEntity<GenericMessageResponse> commissionerAccess() {
        return ResponseEntity.ok(new GenericMessageResponse("Commissioner/Admin access granted"));
    }
}
