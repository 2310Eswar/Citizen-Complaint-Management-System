package com.civic.complaints.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "complaint_attachments")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ComplaintAttachment {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "complaint_id", nullable = false)
    private UUID complaintId;

    @Column(name = "stored_filename", nullable = false, length = 255)
    private String storedFilename;

    @Column(name = "original_filename", nullable = false, length = 255)
    private String originalFilename;

    @Column(name = "mime_type", nullable = false, length = 100)
    private String mimeType;

    @Column(name = "file_size", nullable = false)
    private Long fileSize;

    @Enumerated(EnumType.STRING)
    @Column(name = "attachment_type", nullable = false, length = 30)
    @Builder.Default
    private AttachmentType attachmentType = AttachmentType.BEFORE;

    @Column(length = 64)
    private String sha256;

    private Integer width;

    private Integer height;

    @Column(name = "thumbnail_filename", length = 255)
    private String thumbnailFilename;

    @Column(name = "magic_verified", nullable = false)
    @Builder.Default
    private boolean magicVerified = false;

    @Column(name = "photo_location_matches")
    private Boolean photoLocationMatches;

    @Column(name = "citizen_visible", nullable = false)
    @Builder.Default
    private boolean citizenVisible = false;

    @Column(name = "uploaded_at", nullable = false, updatable = false)
    private Instant uploadedAt;

    @PrePersist
    protected void onCreate() {
        if (this.uploadedAt == null) {
            this.uploadedAt = Instant.now();
        }
    }
}
