package com.civic.complaints.repository;

import com.civic.complaints.entity.Notification;
import com.civic.complaints.entity.NotificationChannelType;
import com.civic.complaints.entity.NotificationStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface NotificationRepository extends JpaRepository<Notification, UUID> {
    List<Notification> findByChannelAndStatus(NotificationChannelType channel, NotificationStatus status);
    List<Notification> findByUserIdOrderBySentAtDesc(UUID userId);

    Page<Notification> findByUserIdAndChannelOrderBySentAtDesc(UUID userId, NotificationChannelType channel, Pageable pageable);

    Page<Notification> findByUserIdAndChannelAndIsReadOrderBySentAtDesc(UUID userId, NotificationChannelType channel, boolean isRead, Pageable pageable);

    long countByUserIdAndChannelAndIsReadFalse(UUID userId, NotificationChannelType channel);

    Optional<Notification> findByIdAndUserId(UUID id, UUID userId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE Notification n SET n.isRead = true WHERE n.userId = :userId AND n.channel = :channel AND n.isRead = false")
    int markAllReadByUserIdAndChannel(@Param("userId") UUID userId, @Param("channel") NotificationChannelType channel);
}
