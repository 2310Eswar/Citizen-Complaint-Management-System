package com.civic.complaints.service.workflow;

import com.civic.complaints.dto.complaint.CommentDtos.CommentDto;
import com.civic.complaints.dto.complaint.CommentDtos.CreateCommentRequest;
import com.civic.complaints.entity.*;
import com.civic.complaints.exception.BusinessException;
import com.civic.complaints.exception.ResourceNotFoundException;
import com.civic.complaints.repository.*;
import com.civic.complaints.security.AccessPolicy;
import com.civic.complaints.security.RateLimitService;
import com.civic.complaints.security.UserPrincipal;
import com.civic.complaints.service.admin.AdminSupport;
import com.civic.complaints.service.complaint.TextSanitizerService;
import com.civic.complaints.service.storage.ImageProcessingService;
import com.civic.complaints.service.storage.ImageProcessingService.ProcessedImage;
import com.civic.complaints.service.storage.StorageService;
import com.civic.complaints.service.storage.StorageService.StoredFilePair;
import com.civic.complaints.service.workflow.ComplaintStateMachine.ActorContext;
import com.civic.complaints.service.workflow.ComplaintStateMachine.ComplaintEvent;
import com.civic.complaints.service.workflow.ComplaintStateMachine.TransitionCommand;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.util.HtmlUtils;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class ComplaintCommentService {

    private final ComplaintRepository complaintRepository;
    private final ComplaintCommentRepository commentRepository;
    private final ComplaintAttachmentRepository attachmentRepository;
    private final OfficerRepository officerRepository;
    private final DepartmentRepository departmentRepository;
    private final ComplaintStateMachine stateMachine;
    private final AccessPolicy accessPolicy;
    private final RateLimitService rateLimitService;
    private final AdminSupport adminSupport;
    private final TextSanitizerService textSanitizerService;
    private final ImageProcessingService imageProcessingService;
    private final StorageService storageService;
    private final Clock clock;

    @Value("${app.complaints.comment-rate-limit-per-min:10}")
    private int commentRateLimitPerMin;

    @Value("${app.complaints.comment-ip-rate-limit-per-min:30}")
    private int commentIpRateLimitPerMin;

    @Transactional
    public CommentDto addComment(UUID complaintId, CreateCommentRequest req, MultipartFile optionalFile) {
        UserPrincipal caller = accessPolicy.currentUser();
        if (caller == null) {
            throw new AccessDeniedException("Authentication required.");
        }

        String ip = adminSupport.resolveClientIp();
        rateLimitService.checkWindowLimit(
                "complaint:comment:user:" + caller.getId(),
                commentRateLimitPerMin,
                Duration.ofMinutes(1),
                "Too many comments posted. Please slow down.");
        rateLimitService.checkWindowLimit(
                "complaint:comment:ip:" + ip,
                commentIpRateLimitPerMin,
                Duration.ofMinutes(1),
                "Too many comments from this network.");

        Complaint target = complaintRepository.findById(complaintId)
                .orElseThrow(() -> new ResourceNotFoundException("Complaint not found"));

        // Resolve authoritative root complaint when a linked reporter comments via child or parent id
        Complaint root = (target.getParentComplaintId() != null)
                ? complaintRepository.findById(target.getParentComplaintId())
                        .orElseThrow(() -> new ResourceNotFoundException("Parent complaint not found"))
                : target;

        boolean isCitizenOwner = caller.getRole() == Role.CITIZEN && Objects.equals(root.getCitizenId(), caller.getId());
        boolean isLinkedCitizen = caller.getRole() == Role.CITIZEN
                && (Objects.equals(target.getCitizenId(), caller.getId())
                    || complaintRepository.existsByParentComplaintIdAndCitizenId(root.getId(), caller.getId()));

        Officer currentOfficer = (caller.getRole() == Role.OFFICER)
                ? officerRepository.findByUserId(caller.getId()).orElse(null)
                : null;

        if (caller.getRole() == Role.CITIZEN) {
            if (!isCitizenOwner && !isLinkedCitizen) {
                // Cross-citizen access returns 404 to prevent complaint existence leakage
                throw new ResourceNotFoundException("Complaint not found");
            }
        } else if (caller.getRole() == Role.ADMIN) {
            throw new AccessDeniedException("Super Admin is read-only on complaint comments.");
        } else {
            boolean isAuthorizedHandler = accessPolicy.canAccessComplaintAsHandler(
                    root.getDepartmentId(),
                    root.getWardId(),
                    root.getWardHeadId(),
                    root.getAssignedOfficerId(),
                    currentOfficer != null ? currentOfficer.getId() : null);
            if (!isAuthorizedHandler) {
                throw new AccessDeniedException("Not authorized to comment on this complaint.");
            }
            Integer lvl = caller.getOfficerLevel();
            if (Integer.valueOf(3).equals(lvl) && !Integer.valueOf(3).equals(root.getEscalationLevel())) {
                throw new AccessDeniedException("Municipal Commissioner is read-only unless complaint is escalated to Level 3.");
            }
        }

        CommentVisibility visibility = req.getVisibility() != null ? req.getVisibility() : CommentVisibility.PUBLIC;
        if (caller.getRole() == Role.CITIZEN && visibility == CommentVisibility.INTERNAL) {
            throw new AccessDeniedException("Citizens may only post PUBLIC comments.");
        }
        if (caller.getRole() == Role.OFFICER
                && caller.getOfficerLevel() != null
                && caller.getOfficerLevel() <= 1
                && visibility == CommentVisibility.PUBLIC) {
            throw new AccessDeniedException("Field Officers and Section Supervisors may only post INTERNAL notes.");
        }

        String sanitizedBody = textSanitizerService.sanitizeControlCharsOnly(req.getBody());
        if (sanitizedBody.isBlank() || sanitizedBody.codePointCount(0, sanitizedBody.length()) > 1000) {
            throw new BusinessException("Comment body must contain between 1 and 1000 characters.");
        }

        Instant now = clock.instant();
        UUID attachmentId = null;
        if (optionalFile != null && !optionalFile.isEmpty()) {
            ProcessedImage img = imageProcessingService.process(
                    optionalFile, root.getLocation().getY(), root.getLocation().getX());
            StoredFilePair pair = storageService.storeComplaintPhoto(
                    img.fullBytes(), img.format().extension(), img.thumbnailBytes());

            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int status) {
                        if (status != TransactionSynchronization.STATUS_COMMITTED) {
                            storageService.deleteQuietly(pair.storedFilename());
                            storageService.deleteQuietly(pair.thumbnailFilename());
                        }
                    }
                });
            }

            ComplaintAttachment savedAtt = attachmentRepository.save(ComplaintAttachment.builder()
                    .complaintId(root.getId())
                    .storedFilename(pair.storedFilename())
                    .thumbnailFilename(pair.thumbnailFilename())
                    .originalFilename(img.sanitizedOriginalFilename())
                    .mimeType(img.format().mimeType())
                    .fileSize((long) img.fullBytes().length)
                    .attachmentType(AttachmentType.CITIZEN_REPLY)
                    .sha256(img.sha256())
                    .width(img.width())
                    .height(img.height())
                    .magicVerified(true)
                    .citizenVisible(true)
                    .photoLocationMatches(img.photoLocationMatches())
                    .uploadedAt(now)
                    .build());
            attachmentId = savedAtt.getId();
        }

        String departmentName = caller.getDepartmentId() != null
                ? departmentRepository.findById(caller.getDepartmentId()).map(Department::getName).orElse(null)
                : null;
        ActorContext actorContext = ActorContext.builder()
                .systemActor(false)
                .userId(caller.getId())
                .role(caller.getRole())
                .officerId(currentOfficer != null ? currentOfficer.getId() : null)
                .officerLevel(caller.getOfficerLevel())
                .departmentId(caller.getDepartmentId())
                .wardId(caller.getWardId())
                .departmentName(departmentName)
                .linkedCitizen(isLinkedCitizen)
                .build();

        CommentKind commentKind;
        if (caller.getRole() == Role.CITIZEN) {
            commentKind = (root.getStatus() == ComplaintStatus.AWAITING_INFO)
                    ? CommentKind.CITIZEN_REPLY
                    : CommentKind.CITIZEN_COMMENT;
        } else if (visibility == CommentVisibility.PUBLIC) {
            commentKind = CommentKind.PUBLIC_UPDATE;
        } else {
            commentKind = CommentKind.INTERNAL_NOTE;
        }

        ComplaintComment savedComment = commentRepository.save(ComplaintComment.builder()
                .complaintId(root.getId())
                .userId(caller.getId())
                .message(sanitizedBody)
                .attachmentId(attachmentId)
                .isCitizenReply(caller.getRole() == Role.CITIZEN)
                .visibility(visibility)
                .commentKind(commentKind)
                .authorRole(actorContext.roleTitle())
                .createdAt(now)
                .build());

        // Citizen comment while AWAITING_INFO automatically resumes via state machine
        if (caller.getRole() == Role.CITIZEN && root.getStatus() == ComplaintStatus.AWAITING_INFO) {
            stateMachine.transition(root, TransitionCommand.builder()
                    .event(ComplaintEvent.CITIZEN_REPLY)
                    .actor(actorContext)
                    .remarks("Citizen replied to clarification request")
                    .build());
        }

        return CommentDto.builder()
                .id(savedComment.getId())
                .complaintId(savedComment.getComplaintId())
                .authorRoleLabel(savedComment.getAuthorRole())
                .message(HtmlUtils.htmlEscape(savedComment.getMessage()))
                .visibility(savedComment.getVisibility())
                .commentKind(savedComment.getCommentKind())
                .citizenReply(savedComment.isCitizenReply())
                .attachmentId(savedComment.getAttachmentId())
                .createdAt(savedComment.getCreatedAt())
                .build();
    }
}
