package com.civic.complaints.dto.admin;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class WardDtos {

    private WardDtos() {}

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "GeoJSON MultiPolygon geometry in SRID 4326 (WGS84 longitude/latitude)")
    public static class GeoJsonMultiPolygonDto {
        @NotBlank(message = "GeoJSON type must be 'MultiPolygon'")
        @Schema(example = "MultiPolygon", allowableValues = {"MultiPolygon"})
        private String type;

        @Schema(description = "Optional SRID check; only 4326 is accepted when provided", example = "4326")
        private Integer srid;

        @NotEmpty(message = "GeoJSON MultiPolygon coordinates must not be empty")
        @Schema(description = "GeoJSON MultiPolygon coordinates [polygon][ring][point][lon, lat]")
        private List<List<List<List<Double>>>> coordinates;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Urban Local Body (ULB) metadata summary")
    public static class UlbSummaryDto {
        private UUID id;
        private String ulbCode;
        private String name;
        private String districtName;
        private String districtCode;
        private String stateCode;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Lightweight active ward summary (no geometry)")
    public static class WardSummaryDto {
        private UUID id;
        private Integer wardNumber;
        private String name;
        private String ulbName;
        private String districtName;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Municipal ward with GeoJSON MultiPolygon boundary (simplified on list endpoints)")
    public static class WardDto {
        private UUID id;
        private Integer wardNumber;
        private String wardCode;
        private String name;
        private String sourceName;
        private String sourceStatus;
        private UUID ulbId;
        private String ulbCode;
        private String ulbName;
        private String districtName;
        private Double centroidLat;
        private Double centroidLng;
        private Double minLat;
        private Double minLng;
        private Double maxLat;
        private Double maxLng;
        private GeoJsonMultiPolygonDto boundary;
        private boolean simplified;
        private BigDecimal areaSqKm;
        private boolean isActive;
        private boolean isProtected;
        private Integer version;
        private Instant createdAt;
        private Instant updatedAt;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Full unsimplified GeoJSON boundary and spatial metadata for a single ward")
    public static class WardBoundaryDto {
        private UUID id;
        private Integer wardNumber;
        private String wardCode;
        private String name;
        private String sourceName;
        private String sourceStatus;
        private UUID ulbId;
        private String ulbCode;
        private String ulbName;
        private String districtName;
        private GeoJsonMultiPolygonDto boundary;
        private BigDecimal areaSqKm;
        private Double centroidLat;
        private Double centroidLng;
        private Double minLat;
        private Double minLng;
        private Double maxLat;
        private Double maxLng;
        private boolean isActive;
        private boolean isProtected;
        private Integer version;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Point-in-polygon ward and ULB resolution result")
    public static class WardLookupDto {
        private UUID wardId;
        private Integer wardNumber;
        private String wardName;
        private BigDecimal areaSqKm;
        private boolean isProtected;
        private boolean fallback;
        private String matchedBy;
        private UlbSummaryDto ulb;
    }

    @Data
    @Schema(description = "Activate and optionally rename an existing imported ward")
    public static class ActivateWardRequest {
        @Size(min = 2, max = 150, message = "Ward name must be between 2 and 150 characters")
        private String name;

        @Min(value = 1, message = "Ward number must be at least 1")
        @Max(value = 9999, message = "Ward number cannot exceed 9999")
        private Integer wardNumber;

        @NotNull(message = "Version is required for optimistic locking")
        private Integer version;
    }

    @Data
    @Schema(description = "Create ward payload")
    public static class CreateWardRequest {
        @NotNull(message = "Ward number is required")
        @Min(value = 1, message = "Ward number must be at least 1")
        @Max(value = 9999, message = "Ward number cannot exceed 9999")
        private Integer wardNumber;

        @NotBlank(message = "Ward name is required")
        @Size(min = 2, max = 100, message = "Ward name must be between 2 and 100 characters")
        private String name;

        @NotNull(message = "GeoJSON boundary is required")
        @jakarta.validation.Valid
        private GeoJsonMultiPolygonDto boundary;
    }

    @Data
    @Schema(description = "Update ward payload")
    public static class UpdateWardRequest {
        @NotNull(message = "Ward number is required")
        @Min(value = 1, message = "Ward number must be at least 1")
        @Max(value = 9999, message = "Ward number cannot exceed 9999")
        private Integer wardNumber;

        @NotBlank(message = "Ward name is required")
        @Size(min = 2, max = 100, message = "Ward name must be between 2 and 100 characters")
        private String name;

        @NotNull(message = "GeoJSON boundary is required")
        @jakarta.validation.Valid
        private GeoJsonMultiPolygonDto boundary;

        @NotNull(message = "Version is required for optimistic locking")
        private Integer version;
    }
}
