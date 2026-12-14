package com.civic.complaints.repository;

import com.civic.complaints.entity.CommentVisibility;
import com.civic.complaints.entity.ComplaintComment;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ComplaintCommentRepository extends JpaRepository<ComplaintComment, UUID> {

    List<ComplaintComment> findByComplaintIdOrderByCreatedAtAsc(UUID complaintId);

    List<ComplaintComment> findByComplaintIdAndVisibilityOrderByCreatedAtAsc(UUID complaintId, CommentVisibility visibility);
}
