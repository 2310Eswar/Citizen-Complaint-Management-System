package com.civic.complaints.service.geo;

import com.civic.complaints.dto.geo.GeoDtos.GeoReverseResponse;
import com.civic.complaints.dto.geo.GeoDtos.GeoSearchResponse;
import com.civic.complaints.exception.BusinessException;
import com.civic.complaints.service.complaint.GeoValidationService;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

class NominatimClientServiceTest {

    private WireMockServer wireMock;
    private GeoValidationService geoValidationService;

    @BeforeEach
    void setUp() {
        wireMock = new WireMockServer(WireMockConfiguration.wireMockConfig().dynamicPort());
        wireMock.start();
        geoValidationService = new GeoValidationService();
    }

    @AfterEach
    void tearDown() {
        if (wireMock != null) {
            wireMock.stop();
        }
    }

    @Test
    @DisplayName("Reverse geocode caches by 4-decimal coordinates, sends User-Agent, and sends zero PII")
    void reverseCacheHitMakesZeroOutboundCallsAndSendsUserAgent() {
        wireMock.stubFor(get(urlPathEqualTo("/reverse"))
                .willReturn(okJson("""
                        {
                          "display_name": "Anna Salai, Chennai, Tamil Nadu, 600002, India",
                          "address": {
                            "road": "Anna Salai",
                            "suburb": "Triplicane",
                            "city": "Chennai",
                            "postcode": "600002"
                          }
                        }
                        """)));

        NominatimClientService client = new NominatimClientService(
                geoValidationService,
                wireMock.baseUrl(),
                "CivicTestAgent/1.0",
                "ops@civic.gov",
                100.0,
                2000,
                2000
        );

        GeoReverseResponse first = client.reverse(13.08001, 80.27001);
        assertFalse(first.isFallback());
        assertFalse(first.isCached());
        assertTrue(first.getAddress().contains("Anna Salai"));

        // Different at 5th decimal -> rounds to identical 13.0800,80.2700 cache key -> zero outbound calls
        GeoReverseResponse second = client.reverse(13.08004, 80.27004);
        assertFalse(second.isFallback());
        assertTrue(second.isCached());
        assertEquals(first.getAddress(), second.getAddress());

        wireMock.verify(1, getRequestedFor(urlPathEqualTo("/reverse"))
                .withHeader("User-Agent", equalTo("CivicTestAgent/1.0 (+ops@civic.gov)"))
                .withoutQueryParam("userId")
                .withoutQueryParam("email"));
    }

    @Test
    @DisplayName("Global Guava RateLimiter throttles distinct uncached calls to <= 1 req/s")
    void rateLimiterHoldsUnderLoad() {
        wireMock.stubFor(get(urlPathEqualTo("/reverse"))
                .willReturn(okJson("{\"display_name\":\"Test Road, Chennai\",\"address\":{\"road\":\"Test Road\"}}")));

        NominatimClientService client = new NominatimClientService(
                geoValidationService,
                wireMock.baseUrl(),
                "CivicTestAgent/1.0",
                "",
                1.0,
                2000,
                2000
        );

        // First call drains any initial burst permit; next 4 distinct calls must pace at >= 1s intervals (>=2.8s)
        client.reverse(13.0050, 80.2050);

        long startMs = System.currentTimeMillis();
        client.reverse(13.0100, 80.2100);
        client.reverse(13.0200, 80.2200);
        client.reverse(13.0300, 80.2300);
        client.reverse(13.0400, 80.2400);
        long elapsedMs = System.currentTimeMillis() - startMs;

        assertTrue(elapsedMs >= 2800, "Expected Guava 1 req/s limiter to pace 4 post-warmup calls (>=2.8s), took " + elapsedMs + " ms");
        wireMock.verify(5, getRequestedFor(urlPathEqualTo("/reverse")));
    }

    @Test
    @DisplayName("Search enforces min 3 chars, URL-encodes query, and caches normalized queries")
    void searchEnforcesMinLengthAndCachesNormalizedQueries() {
        wireMock.stubFor(get(urlPathEqualTo("/search"))
                .willReturn(okJson("""
                        [
                          {"display_name": "Mount Road, Chennai", "lat": "13.0621", "lon": "80.2640", "type": "road"}
                        ]
                        """)));

        NominatimClientService client = new NominatimClientService(
                geoValidationService,
                wireMock.baseUrl(),
                "CivicTestAgent/1.0",
                "",
                100.0,
                2000,
                2000
        );

        assertThrows(BusinessException.class, () -> client.search("ab"));
        assertThrows(BusinessException.class, () -> client.search("  "));

        GeoSearchResponse r1 = client.search("  Mount Road  ");
        assertFalse(r1.isFallback());
        assertFalse(r1.isCached());
        assertEquals(1, r1.getResults().size());

        GeoSearchResponse r2 = client.search("mount   road");
        assertTrue(r2.isCached());
        assertEquals(1, r2.getResults().size());

        wireMock.verify(1, getRequestedFor(urlPathEqualTo("/search")));
    }

    @Test
    @DisplayName("Timeouts and upstream errors trip CircuitBreaker and return graceful fallback without calling upstream when open")
    void timeoutAndCircuitBreakerReturnGracefulFallback() {
        wireMock.stubFor(get(urlPathEqualTo("/reverse"))
                .willReturn(aResponse().withFixedDelay(1500).withStatus(500)));

        NominatimClientService client = new NominatimClientService(
                geoValidationService,
                wireMock.baseUrl(),
                "CivicTestAgent/1.0",
                "",
                100.0,
                1000,
                1000
        );

        // Call 1 & 2 exceed 1000ms read timeout -> trip Resilience4j CircuitBreaker (minimumNumberOfCalls = 2)
        GeoReverseResponse f1 = client.reverse(13.0410, 80.2410);
        GeoReverseResponse f2 = client.reverse(13.0420, 80.2420);
        assertNull(f1.getAddress());
        assertTrue(f1.isFallback());
        assertNull(f2.getAddress());
        assertTrue(f2.isFallback());

        // Call 3 fails fast via open CircuitBreaker without waiting for network or hitting WireMock
        GeoReverseResponse f3 = client.reverse(13.0430, 80.2430);
        assertNull(f3.getAddress());
        assertTrue(f3.isFallback());

        wireMock.verify(2, getRequestedFor(urlPathEqualTo("/reverse")));
    }
}
