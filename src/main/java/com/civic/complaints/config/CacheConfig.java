package com.civic.complaints.config;

import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.caffeine.CaffeineCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.TimeUnit;

@Configuration
@EnableCaching
public class CacheConfig {

    public static final String CACHE_ACTIVE_CATEGORIES = "categoriesActive";
    public static final String CACHE_SLA_POLICIES = "slaPolicies";
    public static final String CACHE_WARD_GEOMETRIES = "wardGeometries";
    public static final String CACHE_ACTIVE_WARDS = "wardsActive";
    public static final String CACHE_SYSTEM_SETTINGS = "systemSettings";

    @Bean
    public CacheManager cacheManager() {
        CaffeineCacheManager manager = new CaffeineCacheManager(
                CACHE_ACTIVE_CATEGORIES,
                CACHE_SLA_POLICIES,
                CACHE_WARD_GEOMETRIES,
                CACHE_ACTIVE_WARDS,
                CACHE_SYSTEM_SETTINGS
        );
        manager.setCaffeine(Caffeine.newBuilder()
                .maximumSize(500)
                .expireAfterWrite(10, TimeUnit.MINUTES));
        return manager;
    }
}
