package com.civic.complaints.controller;

import com.civic.complaints.entity.Notification;
import com.civic.complaints.entity.NotificationChannelType;
import com.civic.complaints.exception.ResourceNotFoundException;
import com.civic.complaints.repository.NotificationRepository;
import com.civic.complaints.security.UserPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/notifications")
@RequiredArgsConstructor
@PreAuthorize("isAuthenticated()")
@Tag(name = "Notifications", description = "Per-user in-app notifications inbox and read-state management")
public class NotificationController {

    private final NotificationRepository notificationRepository;

    @Value("${app.pagination.max-page-size:50}")
    private int maxPageSize;

    @GetMapping
    @Transactional(readOnly = true)
    @Operation(summary = "List current user's IN_APP notifications ordered newest first")
    public ResponseEntity<NotificationPageDto> listMyNotifications(
            @RequestParam(required = false) Boolean unreadOnly,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @AuthenticationPrincipal UserPrincipal principal) {
        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(1, size), maxPageSize);
        Pageable pageable = PageRequest.of(safePage, safeSize);

        Page<Notification> result = Boolean.TRUE.equals(unreadOnly)
                ? notificationRepository.findByUserIdAndChannelAndIsReadOrderBySentAtDesc(
                        principal.getId(), NotificationChannelType.IN_APP, false, pageable)
                : notificationRepository.findByUserIdAndChannelOrderBySentAtDesc(
                        principal.getId(), NotificationChannelType.IN_APP, pageable);

        long unreadCount = notificationRepository.countByUserIdAndChannelAndIsReadFalse(
                principal.getId(), NotificationChannelType.IN_APP);

        List<NotificationItemDto> items = result.getContent().stream().map(this::toDto).toList();
        return ResponseEntity.ok(NotificationPageDto.builder()
                .content(items)
                .page(result.getNumber())
                .size(result.getSize())
                .totalElements(result.getTotalElements())
                .totalPages(result.getTotalPages())
                .first(result.isFirst())
                .last(result.isLast())
                .unreadCount(unreadCount)
                .build());
    }

    @PostMapping("/{id}/read")
    @Transactional
    @Operation(summary = "Mark one notification belonging to the current user as read")
    public ResponseEntity<NotificationItemDto> markRead(
            @PathVariable UUID id,
            @AuthenticationPrincipal UserPrincipal principal) {
        Notification notification = notificationRepository.findByIdAndUserId(id, principal.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Notification not found"));
        if (!notification.isRead()) {
            notification.setRead(true);
            notification = notificationRepository.saveAndFlush(notification);
        }
        return ResponseEntity.ok(toDto(notification));
    }

    @PostMapping("/read-all")
    @Transactional
    @Operation(summary = "Mark all unread IN_APP notifications for the current user as read")
    public ResponseEntity<Map<String, Object>> markAllRead(@AuthenticationPrincipal UserPrincipal principal) {
        int marked = notificationRepository.markAllReadByUserIdAndChannel(principal.getId(), NotificationChannelType.IN_APP);
        return ResponseEntity.ok(Map.of(
                "message", "All notifications marked as read.",
                "markedCount", marked
        ));
    }

    private NotificationItemDto toDto(Notification n) {
        return NotificationItemDto.builder()
                .id(n.getId())
                .complaintId(n.getComplaintId())
                .title(n.getTitle())
                .message(n.getMessage())
                .templateName(n.getTemplateName())
                .isRead(n.isRead())
                .sentAt(n.getSentAt())
                .build();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Single in-app notification belonging strictly to the authenticated user")
    public static class NotificationItemDto {
        private UUID id;
        private UUID complaintId;
        private String title;
        private String message;
        private String templateName;
        private boolean isRead;
        private Instant sentAt;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Paginated per-user notification feed including unread count")
    public static class NotificationPageDto {
        private List<NotificationItemDto> content;
        private int page;
        private int size;
        private long totalElements;
        private int totalPages;
        private boolean first;
        private boolean last;
        private long unreadCount;
    }
}
