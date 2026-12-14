package com.civic.complaints.service.complaint;

import com.civic.complaints.entity.Complaint;
import com.civic.complaints.entity.ComplaintHistory;
import com.civic.complaints.entity.ComplaintStatus;
import com.civic.complaints.repository.ComplaintHistoryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class HistoryService {

    private final ComplaintHistoryRepository historyRepository;
    private final Clock clock;

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordInitialSubmission(Complaint complaint, UUID actorUserId, String remarks) {
        recordTransition(complaint.getId(), null, ComplaintStatus.SUBMITTED,
                actorUserId, "CITIZEN", false, remarks, clock.instant());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public ComplaintHistory recordTransition(
            UUID complaintId,
            ComplaintStatus fromStatus,
            ComplaintStatus toStatus,
            UUID actorUserId,
            String actorRole,
            boolean isInternal,
            String remarks,
            Instant timestamp) {
        ComplaintHistory entry = ComplaintHistory.builder()
                .complaintId(complaintId)
                .fromStatus(fromStatus)
                .toStatus(toStatus)
                .changedByUserId(actorUserId)
                .actorRole(actorRole)
                .isInternal(isInternal)
                .remarks(remarks)
                .createdAt(timestamp != null ? timestamp : clock.instant())
                .build();
        return historyRepository.save(entry);
    }
}
