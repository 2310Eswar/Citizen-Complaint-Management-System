package com.civic.complaints.repository;

import com.civic.complaints.entity.ComplaintIdempotencyKey;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface ComplaintIdempotencyKeyRepository extends JpaRepository<ComplaintIdempotencyKey, UUID> {

    Optional<ComplaintIdempotencyKey> findByCitizenIdAndIdempotencyKey(UUID citizenId, UUID idempotencyKey);

    @Modifying
    @Query("DELETE FROM ComplaintIdempotencyKey k WHERE k.expiresAt <= :now")
    int deleteExpiredBefore(@Param("now") Instant now);
}
