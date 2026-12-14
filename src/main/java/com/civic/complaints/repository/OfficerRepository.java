package com.civic.complaints.repository;

import com.civic.complaints.entity.Officer;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OfficerRepository extends JpaRepository<Officer, UUID>, JpaSpecificationExecutor<Officer> {

    Optional<Officer> findByUserId(UUID userId);

    List<Officer> findByUserIdIn(Collection<UUID> userIds);

    @Query(value = """
            SELECT o.id
            FROM officers o
            JOIN users u ON o.user_id = u.id
            LEFT JOIN complaints c
                   ON c.assigned_officer_id = o.id
                  AND c.parent_complaint_id IS NULL
                  AND c.status NOT IN ('RESOLVED', 'CLOSED', 'REJECTED')
            WHERE o.department_id = :departmentId
              AND o.ward_id = :wardId
              AND o.level = :level
              AND u.is_active = TRUE
            GROUP BY o.id
            ORDER BY COUNT(c.id) ASC, MAX(c.assigned_at) ASC NULLS FIRST, o.id ASC
            LIMIT 1
            """, nativeQuery = true)
    Optional<UUID> findLeastLoadedActiveOfficerInWard(@Param("departmentId") UUID departmentId,
                                                      @Param("wardId") UUID wardId,
                                                      @Param("level") int level);

    @Query(value = """
            SELECT o.id
            FROM officers o
            JOIN users u ON o.user_id = u.id
            WHERE o.department_id = :departmentId
              AND o.level = 2
              AND u.is_active = TRUE
              AND o.is_active = TRUE
            ORDER BY o.id ASC
            """, nativeQuery = true)
    List<UUID> findActiveDeptHeads(@Param("departmentId") UUID departmentId);

    @Query("""
            SELECT o
            FROM Officer o
            JOIN FETCH o.user u
            WHERE o.departmentId = :departmentId
              AND o.level = :level
              AND u.isActive = TRUE
              AND o.isActive = TRUE
            ORDER BY o.id ASC
            """)
    List<Officer> findActiveByDepartmentAndLevel(@Param("departmentId") UUID departmentId,
                                                 @Param("level") int level);

    default Optional<Officer> findActiveDeptHead(UUID departmentId) {
        return findActiveByDepartmentAndLevel(departmentId, 2).stream().findFirst();
    }

    @Query("""
            SELECT CASE WHEN COUNT(o) > 0 THEN TRUE ELSE FALSE END
            FROM Officer o
            JOIN o.user u
            WHERE o.departmentId = :departmentId
              AND o.level = 2
              AND u.isActive = TRUE
              AND (:excludeOfficerId IS NULL OR o.id <> :excludeOfficerId)
            """)
    boolean existsOtherActiveDeptHead(@Param("departmentId") UUID departmentId,
                                      @Param("excludeOfficerId") UUID excludeOfficerId);

    @Query("""
            SELECT o
            FROM Officer o
            JOIN FETCH o.user u
            WHERE o.level = 3
              AND u.isActive = TRUE
              AND o.isActive = TRUE
            ORDER BY o.id ASC
            """)
    List<Officer> findActiveCommissioners();

    interface FieldOfficerCandidateRow {
        UUID getId();
        String getDisplayName();
        Integer getLevel();
        String getDesignation();
        UUID getWardId();
        String getWardName();
        Integer getWardNumber();
        boolean getWardMatch();
        long getOpenComplaintCount();
    }

    @Query(value = """
            SELECT o.id AS id,
                   u.full_name AS displayName,
                   o.level AS level,
                   o.designation AS designation,
                   o.ward_id AS wardId,
                   w.name AS wardName,
                   w.ward_number AS wardNumber,
                   CASE WHEN :complaintWardId IS NOT NULL AND o.ward_id = :complaintWardId THEN TRUE ELSE FALSE END AS wardMatch,
                   COUNT(c.id) AS openComplaintCount
            FROM officers o
            JOIN users u ON o.user_id = u.id
            LEFT JOIN wards w ON w.id = o.ward_id
            LEFT JOIN complaints c
                   ON c.assigned_officer_id = o.id
                  AND c.parent_complaint_id IS NULL
                  AND c.status NOT IN ('RESOLVED', 'CLOSED', 'REJECTED')
            WHERE u.is_active = TRUE
              AND o.is_active = TRUE
              AND o.department_id = :departmentId
              AND o.level = 0
              AND (:excludeOfficerId IS NULL OR o.id <> :excludeOfficerId)
            GROUP BY o.id, u.full_name, o.level, o.designation, o.ward_id, w.name, w.ward_number
            ORDER BY CASE WHEN :complaintWardId IS NOT NULL AND o.ward_id = :complaintWardId THEN 0 ELSE 1 END ASC,
                     COUNT(c.id) ASC,
                     o.id ASC
            """, nativeQuery = true)
    List<FieldOfficerCandidateRow> findFieldOfficerCandidates(
            @Param("departmentId") UUID departmentId,
            @Param("complaintWardId") UUID complaintWardId,
            @Param("excludeOfficerId") UUID excludeOfficerId);

    @Query(value = """
            SELECT o.id AS id,
                   u.full_name AS displayName,
                   o.level AS level,
                   o.designation AS designation,
                   o.ward_id AS wardId,
                   w.name AS wardName,
                   w.ward_number AS wardNumber,
                   CASE WHEN :complaintWardId IS NOT NULL AND o.ward_id = :complaintWardId THEN TRUE ELSE FALSE END AS wardMatch,
                   COUNT(c.id) AS openComplaintCount
            FROM officers o
            JOIN users u ON o.user_id = u.id
            LEFT JOIN wards w ON w.id = o.ward_id
            LEFT JOIN complaints c
                   ON (c.assigned_officer_id = o.id OR (o.level = 1 AND c.ward_head_id = o.id))
                  AND c.parent_complaint_id IS NULL
                  AND c.status NOT IN ('RESOLVED', 'CLOSED', 'REJECTED')
            WHERE u.is_active = TRUE
              AND o.is_active = TRUE
              AND o.department_id = :departmentId
              AND o.level IN (:levels)
              AND (:excludeOfficerId IS NULL OR o.id <> :excludeOfficerId)
            GROUP BY o.id, u.full_name, o.level, o.designation, o.ward_id, w.name, w.ward_number
            ORDER BY o.level DESC,
                     CASE WHEN :complaintWardId IS NOT NULL AND o.ward_id = :complaintWardId THEN 0 ELSE 1 END ASC,
                     COUNT(c.id) ASC,
                     o.id ASC
            """, nativeQuery = true)
    List<FieldOfficerCandidateRow> findAssignmentCandidatesByLevels(
            @Param("departmentId") UUID departmentId,
            @Param("complaintWardId") UUID complaintWardId,
            @Param("levels") Collection<Integer> levels,
            @Param("excludeOfficerId") UUID excludeOfficerId);

    @Query(value = """
            SELECT o.id
            FROM officers o
            JOIN users u ON o.user_id = u.id
            LEFT JOIN complaints c
                   ON c.assigned_officer_id = o.id
                  AND c.parent_complaint_id IS NULL
                  AND c.status NOT IN ('RESOLVED', 'CLOSED', 'REJECTED')
            WHERE o.department_id = :departmentId
              AND o.level = :level
              AND u.is_active = TRUE
            GROUP BY o.id
            ORDER BY COUNT(c.id) ASC, MAX(c.assigned_at) ASC NULLS FIRST, o.id ASC
            LIMIT 1
            """, nativeQuery = true)
    Optional<UUID> findLeastLoadedActiveOfficerInDepartment(@Param("departmentId") UUID departmentId,
                                                            @Param("level") int level);

    @Query(value = """
            SELECT o.id
            FROM officers o
            JOIN users u ON o.user_id = u.id
            LEFT JOIN complaints c
                   ON c.assigned_officer_id = o.id
                  AND c.parent_complaint_id IS NULL
                  AND c.status NOT IN ('RESOLVED', 'CLOSED', 'REJECTED')
            WHERE o.level = 3
              AND u.is_active = TRUE
            GROUP BY o.id
            ORDER BY COUNT(c.id) ASC, MAX(c.assigned_at) ASC NULLS FIRST, o.id ASC
            LIMIT 1
            """, nativeQuery = true)
    Optional<UUID> findLeastLoadedActiveCommissioner();

    @Modifying
    @Query(value = """
            UPDATE complaints
            SET needs_reassignment = TRUE,
                updated_at = CURRENT_TIMESTAMP
            WHERE assigned_officer_id = :officerId
              AND status NOT IN ('RESOLVED', 'CLOSED', 'REJECTED')
            """, nativeQuery = true)
    int flagOpenComplaintsForReassignment(@Param("officerId") UUID officerId);

    interface ReassignmentCandidateRow {
        UUID getId();
        String getDisplayName();
        Integer getLevel();
        String getDesignation();
        long getOpenComplaintCount();
    }

    @Query(value = """
            SELECT o.id AS id,
                   u.full_name AS displayName,
                   o.level AS level,
                   o.designation AS designation,
                   COUNT(c.id) AS openComplaintCount
            FROM officers o
            JOIN users u ON o.user_id = u.id
            LEFT JOIN complaints c
                   ON c.assigned_officer_id = o.id
                  AND c.parent_complaint_id IS NULL
                  AND c.status NOT IN ('RESOLVED', 'CLOSED', 'REJECTED')
            WHERE u.is_active = TRUE
              AND o.department_id = :departmentId
              AND (:wardId IS NULL OR o.ward_id = :wardId OR (:allowDeptWideLevel2 = TRUE AND o.level >= 2))
              AND (:excludeOfficerId IS NULL OR o.id <> :excludeOfficerId)
            GROUP BY o.id, u.full_name, o.level, o.designation
            ORDER BY COUNT(c.id) ASC, o.level ASC, o.id ASC
            """, nativeQuery = true)
    List<ReassignmentCandidateRow> findReassignmentCandidates(
            @Param("departmentId") UUID departmentId,
            @Param("wardId") UUID wardId,
            @Param("allowDeptWideLevel2") boolean allowDeptWideLevel2,
            @Param("excludeOfficerId") UUID excludeOfficerId);
}
