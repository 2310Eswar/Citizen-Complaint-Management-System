package com.civic.complaints.security;

import com.civic.complaints.entity.Role;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.UUID;

/**
 * Central access control policy reused across method-level @PreAuthorize annotations
 * and service layer authorization checks.
 */
@Component("accessPolicy")
public class AccessPolicy {

    public UserPrincipal currentUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof UserPrincipal principal)) {
            return null;
        }
        return principal;
    }

    public boolean isAdmin() {
        UserPrincipal user = currentUser();
        return user != null && user.getRole() == Role.ADMIN;
    }

    public boolean canManageMasterData() {
        return isAdmin();
    }

    public boolean canManageUsers() {
        return isAdmin();
    }

    public boolean canReadMasterData() {
        return currentUser() != null;
    }

    public boolean isOfficer() {
        UserPrincipal user = currentUser();
        return user != null && user.getRole() == Role.OFFICER;
    }

    public boolean isOfficerOrAdmin() {
        UserPrincipal user = currentUser();
        return user != null && (user.getRole() == Role.OFFICER || user.getRole() == Role.ADMIN);
    }

    public boolean isCitizen() {
        UserPrincipal user = currentUser();
        return user != null && user.getRole() == Role.CITIZEN;
    }

    public boolean isCommissionerOrAdmin() {
        UserPrincipal user = currentUser();
        if (user == null) return false;
        if (user.getRole() == Role.ADMIN) return true;
        return user.getRole() == Role.OFFICER && Objects.equals(user.getOfficerLevel(), 3);
    }

    public boolean hasOfficerMinLevel(int minLevel) {
        UserPrincipal user = currentUser();
        if (user == null) return false;
        if (user.getRole() == Role.ADMIN) return true;
        return user.getRole() == Role.OFFICER
                && user.getOfficerLevel() != null
                && user.getOfficerLevel() >= minLevel;
    }

    public boolean canAccessUser(UUID targetUserId) {
        UserPrincipal user = currentUser();
        if (user == null || targetUserId == null) return false;
        if (isAdmin()) return true;
        return user.getId().equals(targetUserId);
    }

    /**
     * Scopes complaint visibility according to RBAC rules:
     * - Admin & Level 3 Commissioner: system-wide read access
     * - Level 2 Department Head: restricted to own department
     * - Level 1 Section Supervisor: restricted to own department AND ward
     * - Level 0 Field Officer: restricted strictly to complaints currently assigned to them
     * - Citizen: restricted to own submitted complaints
     */
    public boolean canAccessComplaint(UUID citizenId, UUID departmentId, UUID wardId) {
        return canAccessComplaint(citizenId, departmentId, wardId, null, null);
    }

    public boolean canAccessComplaint(UUID citizenId,
                                      UUID departmentId,
                                      UUID wardId,
                                      UUID assignedOfficerId,
                                      UUID currentOfficerId) {
        UserPrincipal user = currentUser();
        if (user == null) return false;

        if (user.getRole() == Role.ADMIN) {
            return true;
        }
        if (user.getRole() == Role.CITIZEN) {
            return Objects.equals(user.getId(), citizenId);
        }
        if (user.getRole() == Role.OFFICER) {
            Integer level = user.getOfficerLevel();
            if (level == null) return false;
            if (level >= 3) {
                return true; // Commissioner sees everything (read-only unless escalationLevel == 3)
            }
            if (level == 2) {
                return Objects.equals(user.getDepartmentId(), departmentId);
            }
            if (level == 1) {
                return Objects.equals(user.getDepartmentId(), departmentId)
                        && Objects.equals(user.getWardId(), wardId);
            }
            // Level 0 Field Officer accesses only complaints currently assigned to them (cross-ward allowed)
            return currentOfficerId != null && Objects.equals(assignedOfficerId, currentOfficerId);
        }
        return false;
    }

    public boolean canViewCitizenContact(UUID citizenId, boolean isAnonymous) {
        UserPrincipal user = currentUser();
        if (user == null) return false;
        if (Objects.equals(user.getId(), citizenId)) return true;
        if (isAnonymous) return false;
        return user.getRole() == Role.ADMIN;
    }

    public boolean canAccessComplaintAsHandler(UUID departmentId,
                                               UUID wardId,
                                               UUID assignedOfficerId,
                                               UUID currentOfficerId) {
        return canAccessComplaintAsHandler(departmentId, wardId, null, assignedOfficerId, currentOfficerId);
    }

    public boolean canAccessComplaintAsHandler(UUID departmentId,
                                               UUID wardId,
                                               UUID wardHeadId,
                                               UUID assignedOfficerId,
                                               UUID currentOfficerId) {
        UserPrincipal user = currentUser();
        if (user == null) return false;
        if (user.getRole() == Role.ADMIN) return true;
        if (user.getRole() != Role.OFFICER || user.getOfficerLevel() == null) return false;

        int level = user.getOfficerLevel();
        if (level >= 3) {
            return true;
        }
        if (level == 2) {
            return Objects.equals(user.getDepartmentId(), departmentId);
        }
        if (level == 1) {
            if (wardHeadId != null) {
                return currentOfficerId != null && Objects.equals(wardHeadId, currentOfficerId);
            }
            return Objects.equals(user.getDepartmentId(), departmentId)
                    && Objects.equals(user.getWardId(), wardId);
        }
        // Level 0 sees only complaints currently assigned to them (including cross-ward assignments)
        return currentOfficerId != null && Objects.equals(assignedOfficerId, currentOfficerId);
    }

    public boolean canReassignInScope(UUID departmentId, UUID wardId, Integer escalationLevel) {
        return canReassignInScope(departmentId, wardId, null, escalationLevel, null);
    }

    public boolean canReassignInScope(UUID departmentId,
                                      UUID wardId,
                                      UUID wardHeadId,
                                      Integer escalationLevel,
                                      UUID currentOfficerId) {
        UserPrincipal user = currentUser();
        if (user == null || user.getRole() != Role.OFFICER || user.getOfficerLevel() == null) {
            return false;
        }
        int level = user.getOfficerLevel();
        if (level >= 3) {
            return Integer.valueOf(3).equals(escalationLevel);
        }
        if (level == 2) {
            return Objects.equals(user.getDepartmentId(), departmentId);
        }
        if (level == 1) {
            if (wardHeadId != null) {
                return currentOfficerId != null && Objects.equals(wardHeadId, currentOfficerId);
            }
            return Objects.equals(user.getDepartmentId(), departmentId)
                    && Objects.equals(user.getWardId(), wardId);
        }
        return false;
    }

    public boolean canActAsDepartmentHeadOrEscalatedL3(UUID departmentId, Integer escalationLevel) {
        UserPrincipal user = currentUser();
        if (user == null || user.getRole() != Role.OFFICER || user.getOfficerLevel() == null) {
            return false;
        }
        int level = user.getOfficerLevel();
        if (level >= 3) {
            return Integer.valueOf(3).equals(escalationLevel);
        }
        if (level == 2) {
            return Objects.equals(user.getDepartmentId(), departmentId);
        }
        return false;
    }

    public boolean canViewMaskedCitizenContact() {
        UserPrincipal user = currentUser();
        if (user == null) return false;
        if (user.getRole() == Role.ADMIN) return true;
        return user.getRole() == Role.OFFICER && Objects.equals(user.getOfficerLevel(), 3);
    }
}
