package com.civic.complaints.entity;

import jakarta.persistence.*;
import lombok.*;
import org.locationtech.jts.geom.Point;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "complaints")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Complaint {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "ticket_no", nullable = false, unique = true, length = 30)
    private String ticketNo;

    @Column(name = "citizen_id", nullable = false)
    private UUID citizenId;

    @Column(name = "parent_complaint_id")
    private UUID parentComplaintId;

    @Column(name = "category_id", nullable = false)
    private UUID categoryId;

    @Column(name = "department_id", nullable = false)
    private UUID departmentId;

    @Column(name = "ward_id")
    private UUID wardId;

    @Column(name = "ward_head_id")
    private UUID wardHeadId;

    @Column(name = "ward_review_note", columnDefinition = "TEXT")
    private String wardReviewNote;

    @Column(name = "assigned_officer_id")
    private UUID assignedOfficerId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private PriorityLevel priority;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    @Builder.Default
    private ComplaintStatus status = ComplaintStatus.SUBMITTED;

    @Enumerated(EnumType.STRING)
    @Column(name = "previous_status", length = 30)
    private ComplaintStatus previousStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "status_before_escalation", length = 30)
    private ComplaintStatus statusBeforeEscalation;

    @Column(name = "completion_report", columnDefinition = "TEXT")
    private String completionReport;

    @Column(name = "escalation_handler_id")
    private UUID escalationHandlerId;

    @Column(name = "escalation_level", nullable = false)
    @Builder.Default
    private Integer escalationLevel = 0;

    @Column(nullable = false, columnDefinition = "geometry(Point,4326)")
    private Point location;

    @Column(name = "accuracy_m")
    private Double accuracyM;

    @Column(name = "address_text", nullable = false, columnDefinition = "TEXT")
    private String addressText;

    @Enumerated(EnumType.STRING)
    @Column(name = "address_source", nullable = false, length = 20)
    @Builder.Default
    private AddressSource addressSource = AddressSource.MANUAL;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String description;

    @Column(name = "is_anonymous", nullable = false)
    @Builder.Default
    private boolean isAnonymous = false;

    @Column(name = "affected_count", nullable = false)
    @Builder.Default
    private Integer affectedCount = 1;

    @Column(name = "sla_window_seconds", nullable = false)
    private Long slaWindowSeconds;

    @Column(name = "sla_due_at", nullable = false)
    private Instant slaDueAt;

    @Column(name = "sla_paused_at")
    private Instant slaPausedAt;

    @Column(name = "paused_duration_seconds", nullable = false)
    @Builder.Default
    private Long pausedDurationSeconds = 0L;

    @Column(name = "warning_75_sent", nullable = false)
    @Builder.Default
    private boolean warning75Sent = false;

    @Column(name = "warning_90_sent", nullable = false)
    @Builder.Default
    private boolean warning90Sent = false;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    @Column(name = "closed_at")
    private Instant closedAt;

    @Column(name = "sla_cycle", nullable = false)
    @Builder.Default
    private Integer slaCycle = 1;

    @Column(name = "first_breached_at")
    private Instant firstBreachedAt;

    @Column(name = "final_breach_at")
    private Instant finalBreachAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "sla_outcome", length = 20)
    private SlaOutcome slaOutcome;

    @Column(name = "public_sla_flagged", nullable = false)
    @Builder.Default
    private boolean publicSlaFlagged = false;

    @Column(name = "reopened_at")
    private Instant reopenedAt;

    @Column(name = "needs_reassignment", nullable = false)
    @Builder.Default
    private boolean needsReassignment = false;

    @Column(name = "assigned_at")
    private Instant assignedAt;

    @Column(name = "unassigned_queue", nullable = false)
    @Builder.Default
    private boolean unassignedQueue = false;

    @Column(name = "photo_location_matches")
    private Boolean photoLocationMatches;

    @Version
    @Column(nullable = false)
    @Builder.Default
    private Integer version = 0;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now();
        if (this.createdAt == null) this.createdAt = now;
        if (this.updatedAt == null) this.updatedAt = now;
    }

    @PreUpdate
    protected void onUpdate() {
        this.updatedAt = Instant.now();
    }
}
