package com.civic.complaints.repository;

import com.civic.complaints.entity.Complaint;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ComplaintRepository extends JpaRepository<Complaint, UUID>, JpaSpecificationExecutor<Complaint> {

    @Query(value = "SELECT pg_advisory_xact_lock(hashtextextended(:lockKey, 0))", nativeQuery = true)
    void acquireAdvisoryXactLock(@Param("lockKey") String lockKey);

    @Query(value = """
            SELECT c.id
            FROM complaints c
            WHERE c.category_id = :categoryId
              AND c.parent_complaint_id IS NULL
              AND c.status NOT IN ('RESOLVED', 'CLOSED', 'REJECTED')
              AND ST_DWithin(
                  c.location::geography,
                  ST_SetSRID(ST_MakePoint(:lng, :lat), 4326)::geography,
                  :radiusMeters
              )
            ORDER BY
              ST_Distance(c.location::geography, ST_SetSRID(ST_MakePoint(:lng, :lat), 4326)::geography) ASC,
              c.created_at ASC,
              c.id ASC
            LIMIT 1
            """, nativeQuery = true)
    Optional<UUID> findNearestOpenDuplicateRoot(@Param("categoryId") UUID categoryId,
                                                @Param("lng") double lng,
                                                @Param("lat") double lat,
                                                @Param("radiusMeters") double radiusMeters);

    @Query(value = """
            SELECT c.ticket_no AS ticketNo,
                   cat.name AS categoryName,
                   c.status AS status,
                   c.affected_count AS affectedCount,
                   ST_Distance(c.location::geography, ST_SetSRID(ST_MakePoint(:lng, :lat), 4326)::geography) AS distanceMeters
            FROM complaints c
            JOIN categories cat ON cat.id = c.category_id
            WHERE c.category_id = :categoryId
              AND c.parent_complaint_id IS NULL
              AND c.status NOT IN ('RESOLVED', 'CLOSED', 'REJECTED')
              AND ST_DWithin(
                  c.location::geography,
                  ST_SetSRID(ST_MakePoint(:lng, :lat), 4326)::geography,
                  :radiusMeters
              )
            ORDER BY distanceMeters ASC, c.created_at ASC, c.id ASC
            LIMIT 10
            """, nativeQuery = true)
    List<NearbyComplaintRow> findNearbyOpenCandidates(@Param("categoryId") UUID categoryId,
                                                      @Param("lng") double lng,
                                                      @Param("lat") double lat,
                                                      @Param("radiusMeters") double radiusMeters);

    interface NearbyComplaintRow {
        String getTicketNo();
        String getCategoryName();
        String getStatus();
        Integer getAffectedCount();
        Double getDistanceMeters();
    }

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE Complaint c SET c.affectedCount = c.affectedCount + 1, c.updatedAt = :updatedAt WHERE c.id = :parentId")
    int incrementAffectedCount(@Param("parentId") UUID parentId, @Param("updatedAt") Instant updatedAt);

    Optional<Complaint> findByParentComplaintIdAndCitizenId(UUID parentComplaintId, UUID citizenId);

    boolean existsByParentComplaintIdAndCitizenId(UUID parentComplaintId, UUID citizenId);

    List<Complaint> findByParentComplaintIdOrderByCreatedAtAsc(UUID parentComplaintId);

    @Query(value = """
            SELECT c.*
            FROM complaints c
            LEFT JOIN complaints p ON c.parent_complaint_id = p.id
            WHERE c.citizen_id = :citizenId
              AND (
                    :statusFilter IS NULL
                 OR (:statusFilter = 'SUBMITTED' AND COALESCE(p.status, c.status) IN ('SUBMITTED', 'WARD_ASSIGNED'))
                 OR (:statusFilter = 'IN_PROGRESS' AND COALESCE(p.status, c.status) IN ('IN_PROGRESS', 'AWAITING_WARD_REVIEW', 'AWAITING_REVIEW'))
                 OR (:statusFilter NOT IN ('SUBMITTED', 'IN_PROGRESS', 'WARD_ASSIGNED', 'AWAITING_WARD_REVIEW', 'AWAITING_REVIEW') AND COALESCE(p.status, c.status) = :statusFilter)
              )
              AND (:ticketQuery IS NULL OR UPPER(c.ticket_no) LIKE CONCAT('%', UPPER(:ticketQuery), '%'))
            """,
            countQuery = """
            SELECT COUNT(*)
            FROM complaints c
            LEFT JOIN complaints p ON c.parent_complaint_id = p.id
            WHERE c.citizen_id = :citizenId
              AND (
                    :statusFilter IS NULL
                 OR (:statusFilter = 'SUBMITTED' AND COALESCE(p.status, c.status) IN ('SUBMITTED', 'WARD_ASSIGNED'))
                 OR (:statusFilter = 'IN_PROGRESS' AND COALESCE(p.status, c.status) IN ('IN_PROGRESS', 'AWAITING_WARD_REVIEW', 'AWAITING_REVIEW'))
                 OR (:statusFilter NOT IN ('SUBMITTED', 'IN_PROGRESS', 'WARD_ASSIGNED', 'AWAITING_WARD_REVIEW', 'AWAITING_REVIEW') AND COALESCE(p.status, c.status) = :statusFilter)
              )
              AND (:ticketQuery IS NULL OR UPPER(c.ticket_no) LIKE CONCAT('%', UPPER(:ticketQuery), '%'))
            """,
            nativeQuery = true)
    Page<Complaint> findCitizenComplaints(@Param("citizenId") UUID citizenId,
                                          @Param("statusFilter") String statusFilter,
                                          @Param("ticketQuery") String ticketQuery,
                                          Pageable pageable);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE complaints
            SET status = :toStatus,
                previous_status = :previousStatus,
                status_before_escalation = :statusBeforeEscalation,
                priority = :priority,
                ward_head_id = :wardHeadId,
                ward_review_note = :wardReviewNote,
                assigned_officer_id = :assignedOfficerId,
                assigned_at = :assignedAt,
                escalation_handler_id = :escalationHandlerId,
                completion_report = :completionReport,
                unassigned_queue = :unassignedQueue,
                needs_reassignment = :needsReassignment,
                sla_window_seconds = :slaWindowSeconds,
                sla_due_at = :slaDueAt,
                sla_paused_at = :slaPausedAt,
                paused_duration_seconds = :pausedDurationSeconds,
                warning_75_sent = :warning75Sent,
                warning_90_sent = :warning90Sent,
                sla_cycle = :slaCycle,
                first_breached_at = :firstBreachedAt,
                final_breach_at = :finalBreachAt,
                sla_outcome = :slaOutcome,
                public_sla_flagged = :publicSlaFlagged,
                reopened_at = :reopenedAt,
                resolved_at = :resolvedAt,
                closed_at = :closedAt,
                escalation_level = :escalationLevel,
                version = version + 1,
                updated_at = :updatedAt
            WHERE id = :id
              AND status = :expectedStatus
              AND version = :expectedVersion
              AND escalation_level = :expectedEscalationLevel
              AND sla_cycle = :expectedSlaCycle
            """, nativeQuery = true)
    int transitionStateAtomically(@Param("id") UUID id,
                                  @Param("expectedStatus") String expectedStatus,
                                  @Param("expectedVersion") int expectedVersion,
                                  @Param("expectedEscalationLevel") int expectedEscalationLevel,
                                  @Param("expectedSlaCycle") int expectedSlaCycle,
                                  @Param("toStatus") String toStatus,
                                  @Param("previousStatus") String previousStatus,
                                  @Param("statusBeforeEscalation") String statusBeforeEscalation,
                                  @Param("priority") String priority,
                                  @Param("wardHeadId") UUID wardHeadId,
                                  @Param("wardReviewNote") String wardReviewNote,
                                  @Param("assignedOfficerId") UUID assignedOfficerId,
                                  @Param("assignedAt") Instant assignedAt,
                                  @Param("escalationHandlerId") UUID escalationHandlerId,
                                  @Param("completionReport") String completionReport,
                                  @Param("unassignedQueue") boolean unassignedQueue,
                                  @Param("needsReassignment") boolean needsReassignment,
                                  @Param("slaWindowSeconds") long slaWindowSeconds,
                                  @Param("slaDueAt") Instant slaDueAt,
                                  @Param("slaPausedAt") Instant slaPausedAt,
                                  @Param("pausedDurationSeconds") long pausedDurationSeconds,
                                  @Param("warning75Sent") boolean warning75Sent,
                                  @Param("warning90Sent") boolean warning90Sent,
                                  @Param("slaCycle") int slaCycle,
                                  @Param("firstBreachedAt") Instant firstBreachedAt,
                                  @Param("finalBreachAt") Instant finalBreachAt,
                                  @Param("slaOutcome") String slaOutcome,
                                  @Param("publicSlaFlagged") boolean publicSlaFlagged,
                                  @Param("reopenedAt") Instant reopenedAt,
                                  @Param("resolvedAt") Instant resolvedAt,
                                  @Param("closedAt") Instant closedAt,
                                  @Param("escalationLevel") int escalationLevel,
                                  @Param("updatedAt") Instant updatedAt);

    @Query(value = """
            SELECT c.id
            FROM complaints c
            WHERE c.status IN ('SUBMITTED', 'WARD_ASSIGNED', 'ASSIGNED', 'IN_PROGRESS', 'AWAITING_WARD_REVIEW', 'AWAITING_REVIEW', 'ESCALATED', 'REOPENED')
              AND c.sla_paused_at IS NULL
              AND c.sla_due_at <= CAST(:now AS timestamptz)
              AND c.parent_complaint_id IS NULL
              AND c.final_breach_at IS NULL
            ORDER BY c.sla_due_at ASC
            LIMIT 50
            """, nativeQuery = true)
    List<UUID> findDueForEscalationBatch(@Param("now") Instant now);

    @Query(value = """
            SELECT c.id
            FROM complaints c
            WHERE c.status IN ('SUBMITTED', 'WARD_ASSIGNED', 'ASSIGNED', 'IN_PROGRESS', 'AWAITING_WARD_REVIEW', 'AWAITING_REVIEW', 'ESCALATED', 'REOPENED')
              AND c.sla_paused_at IS NULL
              AND c.sla_due_at > CAST(:now AS timestamptz)
              AND c.parent_complaint_id IS NULL
              AND (
                    (c.warning_75_sent = FALSE AND (1.0 - (EXTRACT(EPOCH FROM (c.sla_due_at - CAST(:now AS timestamptz))) / GREATEST(1, c.sla_window_seconds))) >= 0.75)
                 OR (c.warning_90_sent = FALSE AND (1.0 - (EXTRACT(EPOCH FROM (c.sla_due_at - CAST(:now AS timestamptz))) / GREATEST(1, c.sla_window_seconds))) >= 0.90)
              )
            ORDER BY c.sla_due_at ASC
            LIMIT 50
            """, nativeQuery = true)
    List<UUID> findThresholdWarningCandidatesBatch(@Param("now") Instant now);

    @Query(value = """
            SELECT c.*
            FROM complaints c
            WHERE c.id = :id
              AND c.status IN ('SUBMITTED', 'WARD_ASSIGNED', 'ASSIGNED', 'IN_PROGRESS', 'AWAITING_WARD_REVIEW', 'AWAITING_REVIEW', 'ESCALATED', 'REOPENED')
              AND c.sla_paused_at IS NULL
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    Optional<Complaint> lockActiveUnpausedForUpdateSkipLocked(@Param("id") UUID id);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE complaints
            SET warning_75_sent = :warn75,
                warning_90_sent = :warn90,
                version = version + 1,
                updated_at = :now
            WHERE id = :id
              AND version = :expectedVersion
              AND sla_paused_at IS NULL
              AND sla_due_at > CAST(:now AS timestamptz)
            """, nativeQuery = true)
    int updateWarningFlagsAtomically(@Param("id") UUID id,
                                     @Param("expectedVersion") int expectedVersion,
                                     @Param("warn75") boolean warn75,
                                     @Param("warn90") boolean warn90,
                                     @Param("now") Instant now);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE complaints
            SET final_breach_at = :now,
                public_sla_flagged = TRUE,
                warning_75_sent = TRUE,
                warning_90_sent = TRUE,
                version = version + 1,
                updated_at = :now
            WHERE id = :id
              AND version = :expectedVersion
              AND escalation_level = 3
              AND final_breach_at IS NULL
              AND sla_paused_at IS NULL
              AND sla_due_at <= CAST(:now AS timestamptz)
            """, nativeQuery = true)
    int markFinalLevel3BreachAtomically(@Param("id") UUID id,
                                        @Param("expectedVersion") int expectedVersion,
                                        @Param("now") Instant now);

    @Query(value = """
            SELECT COUNT(*) AS overdue_count, MIN(c.sla_due_at) AS oldest_due_at
            FROM complaints c
            WHERE c.status IN ('SUBMITTED', 'WARD_ASSIGNED', 'ASSIGNED', 'IN_PROGRESS', 'AWAITING_WARD_REVIEW', 'AWAITING_REVIEW', 'ESCALATED', 'REOPENED')
              AND c.sla_paused_at IS NULL
              AND c.sla_due_at <= CAST(:now AS timestamptz)
              AND c.parent_complaint_id IS NULL
            """, nativeQuery = true)
    List<Object[]> getOverdueLagStats(@Param("now") Instant now);

    @Query(value = """
            SELECT c.id
            FROM complaints c
            WHERE c.parent_complaint_id IS NULL
              AND c.status = 'SUBMITTED'
              AND c.created_at <= :cutoff
            ORDER BY c.created_at ASC
            LIMIT 100
            """, nativeQuery = true)
    List<UUID> findStaleSubmittedRootIds(@Param("cutoff") Instant cutoff);

    @Query(value = """
            SELECT c.id
            FROM complaints c
            WHERE c.parent_complaint_id IS NULL
              AND c.assigned_officer_id = :officerId
              AND c.status NOT IN ('RESOLVED', 'CLOSED', 'REJECTED')
            ORDER BY c.created_at ASC
            """, nativeQuery = true)
    List<UUID> findOpenRootIdsAssignedToOfficer(@Param("officerId") UUID officerId);

    @Query(value = """
            SELECT c.status AS status, COUNT(*) AS cnt
            FROM complaints c
            WHERE c.citizen_id = :citizenId
            GROUP BY c.status
            """, nativeQuery = true)
    List<Object[]> countCitizenComplaintsByStatus(@Param("citizenId") UUID citizenId);

    @Query(value = """
            SELECT c.status AS status, COUNT(*) AS cnt
            FROM complaints c
            WHERE c.parent_complaint_id IS NULL
              AND c.assigned_officer_id = :officerId
            GROUP BY c.status
            """, nativeQuery = true)
    List<Object[]> countOfficerAssignedComplaintsByStatus(@Param("officerId") UUID officerId);
}
