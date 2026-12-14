package com.civic.complaints.entity;

import jakarta.persistence.*;
import lombok.*;
import org.locationtech.jts.geom.MultiPolygon;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "wards")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Ward {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "ulb_id")
    private Ulb ulb;

    @Column(name = "ward_number", nullable = false)
    private Integer wardNumber;

    @Column(name = "ward_code", length = 30)
    private String wardCode;

    @Column(nullable = false, length = 150)
    private String name;

    @Column(name = "source_name", length = 200)
    private String sourceName;

    @Column(columnDefinition = "geometry(MultiPolygon,4326)")
    private MultiPolygon boundary;

    @Column(name = "min_lat")
    private Double minLat;

    @Column(name = "min_lng")
    private Double minLng;

    @Column(name = "max_lat")
    private Double maxLat;

    @Column(name = "max_lng")
    private Double maxLng;

    @Column(name = "centroid_lat")
    private Double centroidLat;

    @Column(name = "centroid_lng")
    private Double centroidLng;

    @Column(name = "area_sq_km", precision = 10, scale = 4)
    private BigDecimal areaSqKm;

    @Column(name = "source_status", length = 30)
    private String sourceStatus;

    @Column(name = "source_guid", length = 80)
    private String sourceGuid;

    @Column(name = "is_active", nullable = false)
    @Builder.Default
    private boolean isActive = true;

    @Column(name = "is_protected", nullable = false)
    @Builder.Default
    private boolean isProtected = false;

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
