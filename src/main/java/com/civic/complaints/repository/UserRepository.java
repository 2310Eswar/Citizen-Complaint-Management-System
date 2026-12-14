package com.civic.complaints.repository;

import com.civic.complaints.entity.Role;
import com.civic.complaints.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface UserRepository extends JpaRepository<User, UUID>, JpaSpecificationExecutor<User> {
    Optional<User> findByEmailIgnoreCase(String email);
    Optional<User> findByGoogleSub(String googleSub);
    Optional<User> findByMobile(String mobile);

    Optional<User> findFirstByRole(Role role);

    long countByRole(Role role);

    @Query("SELECT u FROM User u WHERE LOWER(u.email) = LOWER(:identifier) OR u.mobile = :identifier")
    Optional<User> findByEmailOrMobile(@Param("identifier") String identifier);

    @Modifying(flushAutomatically = true)
    @Query("UPDATE User u SET u.lastLoginAt = :now WHERE u.id = :userId")
    void recordLastLoginAt(@Param("userId") UUID userId, @Param("now") Instant now);

    boolean existsByEmailIgnoreCase(String email);
    boolean existsByMobile(String mobile);
}
