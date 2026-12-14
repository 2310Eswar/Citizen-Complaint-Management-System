package com.civic.complaints.security;

import com.civic.complaints.exception.RateLimitExceededException;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * Bucket4j-based in-memory rate limiter keyed by client IP and account identifier.
 */
@Service
public class RateLimitService {

    private final Cache<String, Bucket> buckets = Caffeine.newBuilder()
            .expireAfterAccess(15, TimeUnit.MINUTES)
            .maximumSize(50_000)
            .build();

    public void checkLimit(String action, String ipAddress, String identifier, int maxTokensPerMinute) {
        if (ipAddress != null && !ipAddress.isBlank()) {
            consumeOrThrow(action + ":ip:" + ipAddress, maxTokensPerMinute, Duration.ofMinutes(1),
                    "Too many requests. Please try again later.");
        }
        if (identifier != null && !identifier.isBlank()) {
            consumeOrThrow(action + ":id:" + identifier.trim().toLowerCase(), maxTokensPerMinute, Duration.ofMinutes(1),
                    "Too many requests. Please try again later.");
        }
    }

    public void checkWindowLimit(String bucketKey, int capacity, Duration window, String message) {
        consumeOrThrow(bucketKey, capacity, window, message);
    }

    private void consumeOrThrow(String key, int capacity, Duration window, String message) {
        String cacheKey = key + ":" + capacity + ":" + window.toSeconds();
        Bucket bucket = buckets.get(cacheKey, k -> createBucket(capacity, window));
        ConsumptionProbe probe = bucket.tryConsumeAndReturnRemaining(1);
        if (!probe.isConsumed()) {
            long retryAfterSeconds = Math.max(1L, TimeUnit.NANOSECONDS.toSeconds(probe.getNanosToWaitForRefill()) + 1);
            throw new RateLimitExceededException(message, retryAfterSeconds);
        }
    }

    private Bucket createBucket(int capacity, Duration window) {
        Bandwidth limit = Bandwidth.builder()
                .capacity(capacity)
                .refillIntervally(capacity, window)
                .build();
        return Bucket.builder().addLimit(limit).build();
    }

    public void clearBucketsForTest() {
        buckets.invalidateAll();
    }
}
