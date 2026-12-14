package com.civic.complaints.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "escalations")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Escalation {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "complaint_id", nullable = false)
    private UUID complaintId;

    @Column(name = "from_level", nullable = false)
    private Integer fromLevel;

    @Column(name = "to_level", nullable = false)
    private Integer toLevel;

    @Column(name = "previous_officer_id")
    private UUID previousOfficerId;

    @Column(name = "new_officer_id")
    private UUID newOfficerId;

    @Column(name = "breach_reason", nullable = false, columnDefinition = "TEXT")
    private String breachReason;

    @Column(name = "due_before")
    private Instant dueBefore;

    @Column(name = "due_after")
    private Instant dueAfter;

    @Column(name = "sla_cycle", nullable = false)
    @Builder.Default
    private Integer slaCycle = 1;

    @Column(name = "skipped_levels", length = 20)
    private String skippedLevels;

    @Column(name = "escalated_at", nullable = false, updatable = false)
    private Instant escalatedAt;

    @PrePersist
    protected void onCreate() {
        if (this.escalatedAt == null) {
            this.escalatedAt = Instant.now();
        }
    }
}
