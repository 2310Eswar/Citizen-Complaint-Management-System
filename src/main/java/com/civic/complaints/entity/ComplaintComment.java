package com.civic.complaints.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "comments")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ComplaintComment {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "complaint_id", nullable = false)
    private UUID complaintId;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String message;

    @Column(name = "attachment_url", length = 255)
    private String attachmentUrl;

    @Column(name = "attachment_id")
    private UUID attachmentId;

    @Column(name = "is_citizen_reply", nullable = false)
    @Builder.Default
    private boolean isCitizenReply = false;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    @Builder.Default
    private CommentVisibility visibility = CommentVisibility.PUBLIC;

    @Enumerated(EnumType.STRING)
    @Column(name = "comment_kind", nullable = false, length = 30)
    @Builder.Default
    private CommentKind commentKind = CommentKind.CITIZEN_COMMENT;

    @Column(name = "author_role", length = 160)
    private String authorRole;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    protected void onCreate() {
        if (this.createdAt == null) {
            this.createdAt = Instant.now();
        }
    }
}
