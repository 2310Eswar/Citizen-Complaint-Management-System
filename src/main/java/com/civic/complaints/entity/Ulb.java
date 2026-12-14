package com.civic.complaints.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "ulbs")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Ulb {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "ulb_code", nullable = false, unique = true, length = 20)
    private String ulbCode;

    @Column(nullable = false, length = 150)
    private String name;

    @Column(name = "district_name", nullable = false, length = 150)
    private String districtName;

    @Column(name = "district_code", length = 20)
    private String districtCode;

    @Column(name = "state_code", nullable = false, length = 10)
    @Builder.Default
    private String stateCode = "33";

    @Column(name = "is_active", nullable = false)
    @Builder.Default
    private boolean isActive = true;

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
