package com.civic.complaints.repository;

import com.civic.complaints.entity.OtpPurpose;
import com.civic.complaints.entity.OtpVerification;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface OtpVerificationRepository extends JpaRepository<OtpVerification, UUID> {

    Optional<OtpVerification> findTopByIdentifierAndPurposeAndIsVerifiedFalseOrderByCreatedAtDesc(
            String identifier, OtpPurpose purpose);

    Optional<OtpVerification> findTopByIdentifierAndPurposeOrderByCreatedAtDesc(
            String identifier, OtpPurpose purpose);

    @Modifying
    @Query("UPDATE OtpVerification o SET o.expiresAt = :expiredAt WHERE o.identifier = :identifier AND o.purpose = :purpose AND o.isVerified = false AND o.expiresAt > :expiredAt")
    void invalidatePendingOtps(@Param("identifier") String identifier,
                               @Param("purpose") OtpPurpose purpose,
                               @Param("expiredAt") Instant expiredAt);
}
