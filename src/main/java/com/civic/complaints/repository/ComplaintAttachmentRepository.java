package com.civic.complaints.repository;

import com.civic.complaints.entity.AttachmentType;
import com.civic.complaints.entity.ComplaintAttachment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.UUID;

public interface ComplaintAttachmentRepository extends JpaRepository<ComplaintAttachment, UUID> {

    boolean existsByComplaintIdAndAttachmentType(UUID complaintId, AttachmentType attachmentType);

    long countByComplaintIdAndAttachmentType(UUID complaintId, AttachmentType attachmentType);

    List<ComplaintAttachment> findByComplaintIdOrderByUploadedAtAsc(UUID complaintId);

    List<ComplaintAttachment> findByComplaintIdInOrderByUploadedAtAsc(List<UUID> complaintIds);

    @Query("SELECT a.storedFilename FROM ComplaintAttachment a")
    List<String> findAllStoredFilenames();

    @Query("SELECT a.thumbnailFilename FROM ComplaintAttachment a WHERE a.thumbnailFilename IS NOT NULL")
    List<String> findAllThumbnailFilenames();
}
