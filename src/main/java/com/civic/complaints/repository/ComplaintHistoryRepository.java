package com.civic.complaints.repository;

import com.civic.complaints.entity.ComplaintHistory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ComplaintHistoryRepository extends JpaRepository<ComplaintHistory, UUID> {
    List<ComplaintHistory> findByComplaintIdOrderByCreatedAtAsc(UUID complaintId);
}
