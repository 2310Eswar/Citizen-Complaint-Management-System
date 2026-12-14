package com.civic.complaints.controller;

import com.civic.complaints.dto.geo.GeoDtos.GeoReverseResponse;
import com.civic.complaints.dto.geo.GeoDtos.GeoSearchResponse;
import com.civic.complaints.security.RateLimitService;
import com.civic.complaints.security.UserPrincipal;
import com.civic.complaints.service.admin.AdminSupport;
import com.civic.complaints.service.geo.NominatimClientService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;

@RestController
@RequestMapping("/api/geo")
@RequiredArgsConstructor
@Tag(name = "Geocoding", description = "Rate-limited, cached OSM Nominatim reverse geocoding and explicit address search")
public class GeoController {

    private final NominatimClientService nominatimClientService;
    private final RateLimitService rateLimitService;
    private final AdminSupport adminSupport;

    @Value("${app.geocoding.user-rate-limit-per-min:30}")
    private int userRateLimitPerMin;

    @GetMapping("/reverse")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Reverse geocode latitude and longitude into a street address (graceful fallback on failure)")
    public GeoReverseResponse reverse(
            @RequestParam Double lat,
            @RequestParam Double lon,
            @AuthenticationPrincipal UserPrincipal principal) {
        enforceGeoRateLimit(principal);
        return nominatimClientService.reverse(lat, lon);
    }

    @GetMapping("/search")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Explicit address search (minimum 3 characters, never autocomplete)")
    public GeoSearchResponse search(
            @RequestParam("q") String query,
            @AuthenticationPrincipal UserPrincipal principal) {
        enforceGeoRateLimit(principal);
        return nominatimClientService.search(query);
    }

    private void enforceGeoRateLimit(UserPrincipal principal) {
        String ip = adminSupport.resolveClientIp();
        rateLimitService.checkWindowLimit(
                "geo:user:" + principal.getId(),
                userRateLimitPerMin,
                Duration.ofMinutes(1),
                "Too many geocoding requests. Please try again shortly.");
        rateLimitService.checkWindowLimit(
                "geo:ip:" + ip,
                userRateLimitPerMin * 2,
                Duration.ofMinutes(1),
                "Too many geocoding requests from this network.");
    }
}
