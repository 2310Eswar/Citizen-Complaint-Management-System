package com.civic.complaints.service.complaint;

import com.civic.complaints.entity.AttachmentType;
import com.civic.complaints.entity.Complaint;
import com.civic.complaints.entity.ComplaintAttachment;
import com.civic.complaints.entity.Officer;
import com.civic.complaints.entity.Role;
import com.civic.complaints.exception.BusinessException;
import com.civic.complaints.exception.ResourceNotFoundException;
import com.civic.complaints.repository.ComplaintAttachmentRepository;
import com.civic.complaints.repository.ComplaintRepository;
import com.civic.complaints.repository.OfficerRepository;
import com.civic.complaints.security.AccessPolicy;
import com.civic.complaints.security.UserPrincipal;
import com.civic.complaints.service.storage.StorageService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
@RequiredArgsConstructor
public class AttachmentService {

    private final ComplaintRepository complaintRepository;
    private final ComplaintAttachmentRepository attachmentRepository;
    private final OfficerRepository officerRepository;
    private final AccessPolicy accessPolicy;
    private final StorageService storageService;

    public record AuthorizedAttachmentBinary(
            byte[] content,
            String mimeType,
            String safeDownloadFilename
    ) {}

    @Transactional(readOnly = true)
    public AuthorizedAttachmentBinary loadAuthorizedAttachment(UUID complaintId, UUID attachmentId, String variant) {
        ComplaintAttachment attachment = attachmentRepository.findById(attachmentId)
                .orElseThrow(() -> new ResourceNotFoundException("Attachment not found"));

        if (!attachment.getComplaintId().equals(complaintId)) {
            throw new ResourceNotFoundException("Attachment not found for complaint");
        }

        Complaint complaint = complaintRepository.findById(complaintId)
                .orElseThrow(() -> new ResourceNotFoundException("Complaint not found"));

        UserPrincipal viewer = accessPolicy.currentUser();
        if (viewer == null) {
            throw new AccessDeniedException("Access denied");
        }
        if (viewer.getRole() == Role.CITIZEN) {
            if (!attachment.isCitizenVisible()) {
                throw new ResourceNotFoundException("Attachment not found");
            }
            boolean isOwner = complaint.getCitizenId().equals(viewer.getId());
            boolean isLinkedApprovedAfter = !isOwner
                    && attachment.getAttachmentType() == AttachmentType.AFTER
                    && complaint.getParentComplaintId() == null
                    && complaintRepository.existsByParentComplaintIdAndCitizenId(complaint.getId(), viewer.getId());
            if (!isOwner && !isLinkedApprovedAfter) {
                // Cross-citizen attachment access strictly returns 404 to prevent existence leakage
                throw new ResourceNotFoundException("Attachment not found");
            }
        } else if (viewer.getRole() == Role.OFFICER) {
            UUID officerId = officerRepository.findByUserId(viewer.getId()).map(Officer::getId).orElse(null);
            boolean allowed = accessPolicy.canAccessComplaintAsHandler(
                    complaint.getDepartmentId(),
                    complaint.getWardId(),
                    complaint.getWardHeadId(),
                    complaint.getAssignedOfficerId(),
                    officerId);
            if (!allowed) {
                throw new AccessDeniedException("Access denied");
            }
        } else if (!accessPolicy.canAccessComplaint(
                complaint.getCitizenId(),
                complaint.getDepartmentId(),
                complaint.getWardId())) {
            throw new AccessDeniedException("Access denied");
        }

        String normalizedVariant = (variant == null || variant.isBlank()) ? "full" : variant.trim().toLowerCase();
        String targetFilename;
        String mimeType;
        String ext;

        switch (normalizedVariant) {
            case "thumb" -> {
                targetFilename = attachment.getThumbnailFilename();
                mimeType = "image/webp";
                ext = "webp";
            }
            case "full" -> {
                targetFilename = attachment.getStoredFilename();
                mimeType = attachment.getMimeType();
                ext = extensionForMime(mimeType);
            }
            default -> throw new BusinessException("Invalid variant parameter. Allowed values: full, thumb");
        }

        if (targetFilename == null || targetFilename.isBlank()) {
            throw new ResourceNotFoundException("Requested attachment variant is unavailable");
        }

        byte[] content = storageService.read(targetFilename);
        String safeFilename = "attachment-" + attachment.getId() + "." + ext;
        return new AuthorizedAttachmentBinary(content, mimeType, safeFilename);
    }

    private String extensionForMime(String mimeType) {
        if ("image/jpeg".equalsIgnoreCase(mimeType)) return "jpg";
        if ("image/png".equalsIgnoreCase(mimeType)) return "png";
        if ("image/webp".equalsIgnoreCase(mimeType)) return "webp";
        return "bin";
    }
}
