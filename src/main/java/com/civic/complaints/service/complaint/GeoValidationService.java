package com.civic.complaints.service.complaint;

import com.civic.complaints.config.AppGeoProperties;
import com.civic.complaints.exception.BusinessException;
import com.civic.complaints.exception.UnprocessableEntityException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class GeoValidationService {

    private static final double EARTH_RADIUS_METERS = 6_371_000.0;

    private final AppGeoProperties geoProperties;

    @Autowired
    public GeoValidationService(AppGeoProperties geoProperties) {
        this.geoProperties = geoProperties;
    }

    public GeoValidationService() {
        AppGeoProperties defaults = new AppGeoProperties();
        defaults.setServiceAreas(List.of(
                new AppGeoProperties.ServiceAreaBounds("Chennai", 12.80, 13.30, 79.95, 80.38, 13.0827, 80.2707),
                new AppGeoProperties.ServiceAreaBounds("Coimbatore", 10.90, 11.15, 76.85, 77.10, 11.0168, 76.9558)
        ));
        this.geoProperties = defaults;
    }

    public void validateCoordinates(Double lat, Double lng) {
        validateWgs84(lat, lng);
        boolean inConfiguredArea = geoProperties.getEffectiveServiceAreas().stream()
                .anyMatch(area -> area.contains(lat, lng));
        if (!inConfiguredArea && geoProperties.getServiceArea() != null) {
            inConfiguredArea = geoProperties.getServiceArea().contains(lat, lng);
        }
        if (!inConfiguredArea) {
            throw new UnprocessableEntityException(
                    "Coordinates fall outside the supported municipal service area.");
        }
    }

    public void validateWgs84(Double lat, Double lng) {
        if (lat == null || lng == null || !Double.isFinite(lat) || !Double.isFinite(lng)) {
            throw new BusinessException("Valid finite latitude and longitude are required.");
        }
        if (lat < -90.0 || lat > 90.0 || lng < -180.0 || lng > 180.0) {
            throw new BusinessException("Coordinates out of WGS84 range (latitude [-90, 90], longitude [-180, 180]).");
        }
        if (Math.abs(lat) < 1e-6 && Math.abs(lng) < 1e-6) {
            throw new BusinessException("Coordinates (0, 0) are not valid for complaint location.");
        }
    }

    public void validateAccuracy(Double accuracyMeters) {
        if (accuracyMeters != null && (!Double.isFinite(accuracyMeters) || accuracyMeters < 0.0 || accuracyMeters > 100_000.0)) {
            throw new BusinessException("GPS accuracyMeters must be non-negative and realistic.");
        }
    }

    public double haversineDistanceMeters(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2.0) * Math.sin(dLat / 2.0)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2.0) * Math.sin(dLng / 2.0);
        double c = 2.0 * Math.atan2(Math.sqrt(a), Math.sqrt(1.0 - a));
        return EARTH_RADIUS_METERS * c;
    }
}
