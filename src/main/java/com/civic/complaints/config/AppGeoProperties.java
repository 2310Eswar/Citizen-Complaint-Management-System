package com.civic.complaints.config;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;

@Configuration
@ConfigurationProperties(prefix = "app.geo")
@Getter
@Setter
public class AppGeoProperties {

    private GeoPoint defaultCenter = new GeoPoint(13.0827, 80.2707);
    private ServiceAreaBounds serviceArea = new ServiceAreaBounds(
            "Chennai", 12.80, 13.30, 79.95, 80.38, 13.0827, 80.2707
    );
    private List<ServiceAreaBounds> serviceAreas = new ArrayList<>();

    public List<ServiceAreaBounds> getEffectiveServiceAreas() {
        if (serviceAreas != null && !serviceAreas.isEmpty()) {
            return serviceAreas;
        }
        return serviceArea != null ? List.of(serviceArea) : List.of();
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    public static class GeoPoint {
        private double lat;
        private double lng;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ServiceAreaBounds {
        private String name;
        private double minLat;
        private double maxLat;
        private double minLng;
        private double maxLng;
        private double centerLat;
        private double centerLng;

        public boolean contains(double lat, double lng) {
            return lat >= minLat && lat <= maxLat && lng >= minLng && lng <= maxLng;
        }
    }
}
