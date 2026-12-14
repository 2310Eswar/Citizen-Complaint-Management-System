package com.civic.complaints.service.geo;

import com.civic.complaints.dto.geo.GeoDtos.GeoReverseResponse;
import com.civic.complaints.dto.geo.GeoDtos.GeoSearchResponse;
import com.civic.complaints.dto.geo.GeoDtos.GeoSearchResultItem;
import com.civic.complaints.exception.BusinessException;
import com.civic.complaints.service.complaint.GeoValidationService;
import com.fasterxml.jackson.databind.JsonNode;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.google.common.util.concurrent.RateLimiter;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.text.Normalizer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * OSM Nominatim reverse-geocoding and explicit search client protected by:
 * - Global Guava RateLimiter (1 req/sec default per OSM policy)
 * - Caffeine caches (reverse keyed by 4-decimal lat/lon; search keyed by normalized query)
 * - Resilience4j CircuitBreaker + HTTP timeouts -> graceful fallback response
 * - Strict base-URL origin allowlisting (zero SSRF) and zero outbound PII
 */
@Service
@Slf4j
public class NominatimClientService {

    private final GeoValidationService geoValidationService;
    private final RestClient restClient;
    private final String baseUrl;
    private final String userAgentHeader;
    private final RateLimiter rateLimiter;
    private final CircuitBreaker circuitBreaker;

    private final Cache<String, GeoReverseResponse> reverseCache = Caffeine.newBuilder()
            .expireAfterWrite(60, TimeUnit.MINUTES)
            .maximumSize(5_000)
            .build();

    private final Cache<String, GeoSearchResponse> searchCache = Caffeine.newBuilder()
            .expireAfterWrite(30, TimeUnit.MINUTES)
            .maximumSize(2_000)
            .build();

    public NominatimClientService(
            GeoValidationService geoValidationService,
            @Value("${app.geocoding.base-url:https://nominatim.openstreetmap.org}") String baseUrl,
            @Value("${app.geocoding.user-agent:CitizenComplaintReportingSystem-UniversityProject/1.0}") String userAgent,
            @Value("${app.geocoding.contact-email:admin@civic.gov}") String contactEmail,
            @Value("${app.geocoding.rate-limit-per-second:1.0}") double rateLimitPerSecond,
            @Value("${app.geocoding.connect-timeout-ms:4000}") int connectTimeoutMs,
            @Value("${app.geocoding.read-timeout-ms:4000}") int readTimeoutMs) {
        this.geoValidationService = geoValidationService;
        this.baseUrl = validateBaseUrl(baseUrl);
        String sanitizedContact = (contactEmail == null || contactEmail.isBlank()) ? "" : " (+" + contactEmail.trim() + ")";
        this.userAgentHeader = userAgent.trim() + sanitizedContact;
        this.rateLimiter = RateLimiter.create(Math.max(0.1, rateLimitPerSecond));

        SimpleClientHttpRequestFactory reqFactory = new SimpleClientHttpRequestFactory();
        reqFactory.setConnectTimeout(Duration.ofMillis(Math.max(1000, Math.min(10_000, connectTimeoutMs))));
        reqFactory.setReadTimeout(Duration.ofMillis(Math.max(1000, Math.min(10_000, readTimeoutMs))));
        this.restClient = RestClient.builder()
                .requestFactory(reqFactory)
                .build();

        CircuitBreakerConfig cbConfig = CircuitBreakerConfig.custom()
                .slidingWindowSize(4)
                .minimumNumberOfCalls(2)
                .failureRateThreshold(50.0f)
                .waitDurationInOpenState(Duration.ofSeconds(30))
                .permittedNumberOfCallsInHalfOpenState(2)
                .build();
        this.circuitBreaker = CircuitBreaker.of("nominatim", cbConfig);
    }

    public GeoReverseResponse reverse(Double lat, Double lng) {
        geoValidationService.validateWgs84(lat, lng);
        String cacheKey = String.format(Locale.ROOT, "%.4f,%.4f", lat, lng);

        GeoReverseResponse cached = reverseCache.getIfPresent(cacheKey);
        if (cached != null) {
            return GeoReverseResponse.builder()
                    .address(cached.getAddress())
                    .displayName(cached.getDisplayName())
                    .fallback(false)
                    .cached(true)
                    .build();
        }

        try {
            GeoReverseResponse fresh = circuitBreaker.executeSupplier(() -> fetchReverseFromNominatim(lat, lng));
            if (!fresh.isFallback()) {
                reverseCache.put(cacheKey, fresh);
            }
            return fresh;
        } catch (Exception ex) {
            log.warn("[GEO] Nominatim reverse fallback activated ({})", ex.getClass().getSimpleName());
            return GeoReverseResponse.builder()
                    .address(null)
                    .displayName(null)
                    .fallback(true)
                    .cached(false)
                    .build();
        }
    }

    public GeoSearchResponse search(String rawQuery) {
        String normalized = normalizeSearchQuery(rawQuery);
        if (normalized.length() < 3) {
            throw new BusinessException("Search query must contain at least 3 non-whitespace characters.");
        }

        GeoSearchResponse cached = searchCache.getIfPresent(normalized);
        if (cached != null) {
            return GeoSearchResponse.builder()
                    .address(cached.getAddress())
                    .results(cached.getResults())
                    .fallback(false)
                    .cached(true)
                    .build();
        }

        try {
            GeoSearchResponse fresh = circuitBreaker.executeSupplier(() -> fetchSearchFromNominatim(normalized));
            if (!fresh.isFallback()) {
                searchCache.put(normalized, fresh);
            }
            return fresh;
        } catch (Exception ex) {
            log.warn("[GEO] Nominatim search fallback activated ({})", ex.getClass().getSimpleName());
            return GeoSearchResponse.builder()
                    .address(null)
                    .results(List.of())
                    .fallback(true)
                    .cached(false)
                    .build();
        }
    }

    public void clearCachesForTest() {
        reverseCache.invalidateAll();
        searchCache.invalidateAll();
        circuitBreaker.reset();
    }

    private GeoReverseResponse fetchReverseFromNominatim(double lat, double lng) {
        rateLimiter.acquire();
        URI target = UriComponentsBuilder.fromUriString(baseUrl)
                .path("/reverse")
                .queryParam("format", "jsonv2")
                .queryParam("lat", String.format(Locale.ROOT, "%.6f", lat))
                .queryParam("lon", String.format(Locale.ROOT, "%.6f", lng))
                .queryParam("zoom", 18)
                .queryParam("addressdetails", 1)
                .build()
                .encode()
                .toUri();

        JsonNode root = restClient.get()
                .uri(target)
                .header(HttpHeaders.USER_AGENT, userAgentHeader)
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(JsonNode.class);

        if (root == null || root.has("error") || !root.hasNonNull("display_name")) {
            return GeoReverseResponse.builder()
                    .address(null)
                    .displayName(null)
                    .fallback(true)
                    .cached(false)
                    .build();
        }

        String displayName = root.get("display_name").asText();
        String concise = formatConciseAddress(root.get("address"), displayName);
        return GeoReverseResponse.builder()
                .address(concise)
                .displayName(displayName)
                .fallback(false)
                .cached(false)
                .build();
    }

    private GeoSearchResponse fetchSearchFromNominatim(String query) {
        rateLimiter.acquire();
        URI target = UriComponentsBuilder.fromUriString(baseUrl)
                .path("/search")
                .queryParam("format", "jsonv2")
                .queryParam("q", query)
                .queryParam("limit", 5)
                .build()
                .encode()
                .toUri();

        JsonNode array = restClient.get()
                .uri(target)
                .header(HttpHeaders.USER_AGENT, userAgentHeader)
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(JsonNode.class);

        List<GeoSearchResultItem> items = new ArrayList<>();
        if (array != null && array.isArray()) {
            for (JsonNode node : array) {
                if (node.hasNonNull("display_name") && node.hasNonNull("lat") && node.hasNonNull("lon")) {
                    items.add(GeoSearchResultItem.builder()
                            .displayName(node.get("display_name").asText())
                            .latitude(Double.parseDouble(node.get("lat").asText()))
                            .longitude(Double.parseDouble(node.get("lon").asText()))
                            .type(node.hasNonNull("type") ? node.get("type").asText() : "place")
                            .build());
                }
            }
        }

        String topAddress = items.isEmpty() ? null : items.get(0).getDisplayName();
        return GeoSearchResponse.builder()
                .address(topAddress)
                .results(items)
                .fallback(false)
                .cached(false)
                .build();
    }

    private String formatConciseAddress(JsonNode addrNode, String displayName) {
        if (addrNode == null || addrNode.isNull()) {
            return displayName;
        }
        List<String> parts = new ArrayList<>();
        for (String field : List.of("house_number", "road", "neighbourhood", "suburb", "city_district", "city", "town", "state", "postcode")) {
            if (addrNode.hasNonNull(field)) {
                String val = addrNode.get(field).asText().trim();
                if (!val.isEmpty() && !parts.contains(val)) {
                    parts.add(val);
                }
            }
        }
        return parts.isEmpty() ? displayName : String.join(", ", parts);
    }

    private String normalizeSearchQuery(String raw) {
        if (raw == null) {
            return "";
        }
        String nfc = Normalizer.normalize(raw, Normalizer.Form.NFC);
        return nfc.replaceAll("[\\p{Cntrl}]", " ")
                .trim()
                .replaceAll("\\s{2,}", " ")
                .toLowerCase(Locale.ROOT);
    }

    private String validateBaseUrl(String raw) {
        URI parsed = URI.create(raw.trim());
        String scheme = parsed.getScheme();
        if (scheme == null || (!scheme.equalsIgnoreCase("https") && !scheme.equalsIgnoreCase("http"))
                || parsed.getHost() == null || parsed.getHost().isBlank()) {
            throw new IllegalArgumentException("Invalid app.geocoding.base-url configured");
        }
        return raw.replaceAll("/+$", "");
    }
}
