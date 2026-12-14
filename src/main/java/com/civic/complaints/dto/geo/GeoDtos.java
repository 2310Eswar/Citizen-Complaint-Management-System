package com.civic.complaints.dto.geo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

public final class GeoDtos {

    private GeoDtos() {}

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Reverse geocoding result from OSM Nominatim or graceful fallback")
    public static class GeoReverseResponse {
        @Schema(description = "Formatted street/area address, or null on fallback", nullable = true)
        private String address;

        @Schema(description = "Full display name returned by geocoder", nullable = true)
        private String displayName;

        @Schema(description = "True when Nominatim timed out, failed, or circuit breaker is open")
        private boolean fallback;

        @Schema(description = "True when served from in-memory Caffeine cache")
        private boolean cached;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Address search result list from OSM Nominatim or graceful fallback")
    public static class GeoSearchResponse {
        @Schema(description = "Primary match address if available, else null on empty/fallback", nullable = true)
        private String address;

        @Schema(description = "Matching candidate locations")
        private List<GeoSearchResultItem> results;

        @Schema(description = "True when Nominatim timed out, failed, or circuit breaker is open")
        private boolean fallback;

        @Schema(description = "True when served from in-memory Caffeine cache")
        private boolean cached;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class GeoSearchResultItem {
        private String displayName;
        private Double latitude;
        private Double longitude;
        private String type;
    }
}
