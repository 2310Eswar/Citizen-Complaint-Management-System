package com.civic.complaints.dto.admin;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public final class SystemAdminDtos {

    private SystemAdminDtos() {}

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Admin SLA time-scale setting")
    public static class SlaScaleSettingDto {
        private String key;
        private double slaTimeScale;
        private boolean demoTimingActive;
        private String description;
        private UUID updatedByUserId;
        private Integer version;
        private Instant updatedAt;
    }

    @Data
    @Schema(description = "Update SLA time scale payload")
    public static class UpdateSlaScaleRequest {
        @NotNull(message = "slaTimeScale is required")
        private Double slaTimeScale;

        @NotNull(message = "Version is required for optimistic locking")
        private Integer version;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Public system configuration flags and non-sensitive map bounds")
    public static class PublicSettingsDto {
        private boolean demoTimingActive;
        private GeoPointDto defaultMapCenter;
        private java.util.List<ServiceAreaDto> serviceAreas;
        private String googleClientId;
        private boolean googleSignInEnabled;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class GeoPointDto {
        private double lat;
        private double lng;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ServiceAreaDto {
        private String name;
        private double minLat;
        private double maxLat;
        private double minLng;
        private double maxLng;
        private double centerLat;
        private double centerLng;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Immutable admin audit log entry (no secrets or passwords)")
    public static class AdminAuditLogDto {
        private UUID id;
        private UUID actorUserId;
        private String actorEmail;
        private String action;
        private String entityType;
        private UUID entityId;
        private String reason;
        private Map<String, Object> beforeState;
        private Map<String, Object> afterState;
        private String ipAddress;
        private Instant createdAt;
    }
}
