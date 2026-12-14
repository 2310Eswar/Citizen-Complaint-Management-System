package com.civic.complaints.security;

import com.civic.complaints.entity.Role;
import com.civic.complaints.repository.UserRepository;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Service
@RequiredArgsConstructor
public class UserAuthStateService {

    public record UserAuthState(
            boolean active,
            long tokenVersion,
            Instant lockedUntil,
            Role role,
            Instant anonymizedAt
    ) {}

    private final UserRepository userRepository;

    private final Cache<UUID, UserAuthState> stateCache = Caffeine.newBuilder()
            .maximumSize(20_000)
            .expireAfterWrite(10, TimeUnit.SECONDS)
            .build();

    @Transactional(readOnly = true)
    public UserAuthState getAuthState(UUID userId) {
        if (userId == null) {
            return null;
        }
        UserAuthState cached = stateCache.getIfPresent(userId);
        if (cached != null) {
            return cached;
        }
        UserAuthState loaded = userRepository.findById(userId)
                .map(u -> new UserAuthState(
                        u.isActive(),
                        u.getTokenVersion(),
                        u.getLockedUntil(),
                        u.getRole(),
                        u.getAnonymizedAt()
                ))
                .orElse(null);
        if (loaded != null) {
            stateCache.put(userId, loaded);
        }
        return loaded;
    }

    public void evict(UUID userId) {
        if (userId != null) {
            stateCache.invalidate(userId);
        }
    }
}
