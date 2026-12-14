package com.civic.complaints.service.workflow;

import com.civic.complaints.entity.*;
import com.civic.complaints.repository.ComplaintRepository;
import com.civic.complaints.repository.NotificationRepository;
import com.civic.complaints.repository.OfficerRepository;
import com.civic.complaints.repository.UserRepository;
import com.civic.complaints.service.notification.MailEvents;
import com.civic.complaints.service.notification.MailTemplate;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.*;

/**
 * Publishes privacy-safe after-commit email events and persists IN_APP notification rows
 * for citizens, linked child reporters, and assigned officers without exposing description,
 * address, or personal contact data in email notifications.
 */
@Service
@RequiredArgsConstructor
public class WorkflowNotificationService {

    private final ComplaintRepository complaintRepository;
    private final UserRepository userRepository;
    private final OfficerRepository officerRepository;
    private final NotificationRepository notificationRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;

    public static ComplaintStatus projectCitizenStatus(ComplaintStatus status) {
        if (status == null) {
            return null;
        }
        if (status == ComplaintStatus.WARD_ASSIGNED) {
            return ComplaintStatus.SUBMITTED;
        }
        if (status == ComplaintStatus.AWAITING_WARD_REVIEW || status == ComplaintStatus.AWAITING_REVIEW) {
            return ComplaintStatus.IN_PROGRESS;
        }
        return status;
    }

    public void notifyManualIntakePendingAssignment(Complaint rootComplaint, UUID deptHeadOfficerId) {
        if (deptHeadOfficerId != null) {
            notifyOfficerByOfficerId(
                    deptHeadOfficerId,
                    rootComplaint,
                    MailTemplate.COMPLAINT_AWAITING_ASSIGNMENT,
                    rootComplaint.getStatus(),
                    "Department Head",
                    "New complaint awaiting assignment: " + rootComplaint.getTicketNo(),
                    "Ticket " + rootComplaint.getTicketNo() + " awaits Field Officer assignment."
            );
        }
    }

    public void notifyAssignment(Complaint rootComplaint, UUID assignedOfficerId, ComplaintStatus effectiveStatus) {
        if (assignedOfficerId != null) {
            officerRepository.findById(assignedOfficerId).ifPresent(officer -> {
                User officerUser = officer.getUser();
                if (officerUser != null && officerUser.isActive()) {
                    persistAndPublish(
                            officerUser,
                            rootComplaint.getId(),
                            MailTemplate.COMPLAINT_ASSIGNED,
                            rootComplaint.getTicketNo(),
                            effectiveStatus,
                            "Assigned ticket " + rootComplaint.getTicketNo(),
                            "Ticket " + rootComplaint.getTicketNo() + " (" + effectiveStatus + ") is assigned to your queue.",
                            "Field Officer",
                            false
                    );
                }
            });
        }
        notifyCitizenAndLinkedReporters(rootComplaint, MailTemplate.COMPLAINT_ASSIGNED, effectiveStatus);
    }

    public void notifyWardHeadDelegated(Complaint rootComplaint, UUID wardHeadOfficerId) {
        if (wardHeadOfficerId != null) {
            notifyOfficerByOfficerId(
                    wardHeadOfficerId,
                    rootComplaint,
                    MailTemplate.COMPLAINT_AWAITING_ASSIGNMENT,
                    ComplaintStatus.WARD_ASSIGNED,
                    "Ward Head",
                    "Complaint delegated to your ward: " + rootComplaint.getTicketNo(),
                    "Department Head assigned ticket " + rootComplaint.getTicketNo() + " to you for Field Officer assignment."
            );
        }
    }

    public void notifyWorkCompletedAwaitingWardReview(Complaint rootComplaint, UUID wardHeadOfficerId) {
        if (wardHeadOfficerId != null) {
            notifyOfficerByOfficerId(
                    wardHeadOfficerId,
                    rootComplaint,
                    MailTemplate.WORK_COMPLETED_REVIEW,
                    ComplaintStatus.AWAITING_WARD_REVIEW,
                    "Ward Head",
                    "Field visit update ready for review: " + rootComplaint.getTicketNo(),
                    "Field Officer submitted field visit completion report and AFTER photo for " + rootComplaint.getTicketNo() + ". Please review and update Department Head."
            );
        }
    }

    public void notifyWardReviewForwardedToHead(Complaint rootComplaint, UUID deptHeadOfficerId) {
        if (deptHeadOfficerId != null) {
            notifyOfficerByOfficerId(
                    deptHeadOfficerId,
                    rootComplaint,
                    MailTemplate.WORK_COMPLETED_REVIEW,
                    ComplaintStatus.AWAITING_REVIEW,
                    "Department Head",
                    "Ward Head submitted review update: " + rootComplaint.getTicketNo(),
                    "Ward Head verified field work and updated ticket " + rootComplaint.getTicketNo() + " for final Department Head approval."
            );
        }
    }

    public void notifyWorkCompletedAwaitingReview(Complaint rootComplaint, UUID deptHeadOfficerId) {
        if (deptHeadOfficerId != null) {
            notifyOfficerByOfficerId(
                    deptHeadOfficerId,
                    rootComplaint,
                    MailTemplate.WORK_COMPLETED_REVIEW,
                    ComplaintStatus.AWAITING_REVIEW,
                    "Department Head",
                    "Work submitted for review: " + rootComplaint.getTicketNo(),
                    "Field Officer submitted completion report and resolution photo for " + rootComplaint.getTicketNo() + "."
            );
        }
    }

    public void notifyReturnedForRework(Complaint rootComplaint, UUID fieldOfficerId) {
        if (fieldOfficerId != null) {
            notifyOfficerByOfficerId(
                    fieldOfficerId,
                    rootComplaint,
                    MailTemplate.RETURNED_FOR_REWORK,
                    ComplaintStatus.IN_PROGRESS,
                    "Field Officer",
                    "Returned for further work: " + rootComplaint.getTicketNo(),
                    "Department review returned ticket " + rootComplaint.getTicketNo() + " for follow-up action."
            );
        }
    }

    public void notifyDepartmentPublicUpdate(Complaint rootComplaint, ComplaintStatus status, String actorRoleTitle) {
        ComplaintStatus citizenStatus = projectCitizenStatus(status);
        Set<UUID> recipientUserIds = loadCitizenAndLinkedUserIds(rootComplaint);
        List<User> recipients = userRepository.findAllById(recipientUserIds);
        String title = "Department update: " + rootComplaint.getTicketNo();
        String msg = actorRoleTitle + " posted an update on ticket " + rootComplaint.getTicketNo() + " (" + citizenStatus.name() + ").";
        for (User user : recipients) {
            persistAndPublish(user, rootComplaint.getId(), MailTemplate.DEPARTMENT_UPDATE,
                    rootComplaint.getTicketNo(), citizenStatus, title, msg, actorRoleTitle, true);
        }
    }

    public void notifyDeptHeadCommissionerAction(Complaint rootComplaint,
                                                 UUID deptHeadOfficerId,
                                                 String actionLabel) {
        if (deptHeadOfficerId == null) {
            return;
        }
        notifyOfficerByOfficerId(
                deptHeadOfficerId,
                rootComplaint,
                MailTemplate.ESCALATION_HANDLER,
                rootComplaint.getStatus(),
                "Department Head",
                "Commissioner action on escalated ticket: " + rootComplaint.getTicketNo(),
                "Municipal Commissioner executed " + actionLabel + " on escalated ticket " + rootComplaint.getTicketNo() + "."
        );
    }

    public void notifyAdminBreakGlassPending(Complaint rootComplaint) {
        userRepository.findAll().stream()
                .filter(u -> u.getRole() == Role.ADMIN && u.isActive())
                .forEach(admin -> persistAndPublish(
                        admin,
                        rootComplaint.getId(),
                        MailTemplate.COMPLAINT_AWAITING_ASSIGNMENT,
                        rootComplaint.getTicketNo(),
                        rootComplaint.getStatus(),
                        "Break-glass assignment needed: " + rootComplaint.getTicketNo(),
                        "Ticket " + rootComplaint.getTicketNo() + " awaits assignment because the department has no active Department Head.",
                        "Super Admin",
                        false
                ));
    }

    public void notifyCitizenAndLinkedReporters(Complaint rootComplaint, MailTemplate template, ComplaintStatus effectiveStatus) {
        ComplaintStatus citizenStatus = projectCitizenStatus(effectiveStatus);
        Set<UUID> recipientUserIds = loadCitizenAndLinkedUserIds(rootComplaint);

        List<User> recipients = userRepository.findAllById(recipientUserIds);
        String title = buildInAppTitle(template, rootComplaint.getTicketNo());
        String msg = buildInAppMessage(template, rootComplaint.getTicketNo(), citizenStatus);

        for (User user : recipients) {
            persistAndPublish(user, rootComplaint.getId(), template, rootComplaint.getTicketNo(), citizenStatus, title, msg, null, true);
        }
    }

    public void notifyOfficerByOfficerId(UUID officerId,
                                         Complaint complaint,
                                         MailTemplate template,
                                         ComplaintStatus status,
                                         String levelLabel,
                                         String title,
                                         String message) {
        if (officerId == null) {
            return;
        }
        officerRepository.findById(officerId).ifPresent(officer -> {
            User officerUser = officer.getUser();
            if (officerUser != null && officerUser.isActive()) {
                persistAndPublish(officerUser, complaint.getId(), template, complaint.getTicketNo(),
                        status, title, message, levelLabel, false);
            }
        });
    }

    public void notifyEscalationCitizens(Complaint rootComplaint, int toLevel, ComplaintStatus status) {
        ComplaintStatus citizenStatus = projectCitizenStatus(status);
        Set<UUID> recipientUserIds = loadCitizenAndLinkedUserIds(rootComplaint);
        List<User> recipients = userRepository.findAllById(recipientUserIds);
        String levelLabel = "Level " + toLevel;
        String title = "Complaint escalated to " + levelLabel + ": " + rootComplaint.getTicketNo();
        String msg = "Ticket " + rootComplaint.getTicketNo() + " has escalated automatically to " + levelLabel + ".";
        for (User user : recipients) {
            persistAndPublish(user, rootComplaint.getId(), MailTemplate.ESCALATION_CITIZEN,
                    rootComplaint.getTicketNo(), citizenStatus, title, msg, levelLabel, true);
        }
    }

    private Set<UUID> loadCitizenAndLinkedUserIds(Complaint rootComplaint) {
        Set<UUID> recipientUserIds = new LinkedHashSet<>();
        recipientUserIds.add(rootComplaint.getCitizenId());
        for (Complaint child : complaintRepository.findByParentComplaintIdOrderByCreatedAtAsc(rootComplaint.getId())) {
            recipientUserIds.add(child.getCitizenId());
        }
        return recipientUserIds;
    }

    private void persistAndPublish(User recipient,
                                   UUID complaintId,
                                   MailTemplate template,
                                   String ticketNo,
                                   ComplaintStatus status,
                                   String inAppTitle,
                                   String inAppMessage,
                                   String levelLabel,
                                   boolean citizenFacing) {
        ComplaintStatus safeStatus = citizenFacing ? projectCitizenStatus(status) : status;
        Instant now = clock.instant();
        notificationRepository.save(Notification.builder()
                .userId(recipient.getId())
                .complaintId(complaintId)
                .title(inAppTitle)
                .message(inAppMessage)
                .channel(NotificationChannelType.IN_APP)
                .status(NotificationStatus.PENDING)
                .templateName(template.getCode())
                .isRead(false)
                .sentAt(now)
                .build());

        if (shouldSendEmail(recipient, template) && recipient.getEmail() != null && !recipient.getEmail().isBlank()) {
            Map<String, Object> vars = new LinkedHashMap<>();
            vars.put("ticketNo", ticketNo);
            vars.put("status", safeStatus.name());
            vars.put("recipientName", recipient.getFullName());
            if (levelLabel != null && !levelLabel.isBlank()) {
                vars.put("levelLabel", levelLabel);
                vars.put("roleLabel", levelLabel);
            }
            eventPublisher.publishEvent(new MailEvents.NotificationEmailEvent(
                    recipient.getId(),
                    complaintId,
                    recipient.getEmail(),
                    recipient.getPreferredLanguage(),
                    template,
                    vars
            ));
        }
    }

    private boolean shouldSendEmail(User recipient, MailTemplate template) {
        if (template.isCriticalAuth()) {
            return true;
        }
        Map<String, Boolean> prefs = recipient.getNotificationPreferences();
        if (prefs == null || prefs.isEmpty()) {
            return true;
        }
        boolean isSlaAlert = template == MailTemplate.SLA_WARNING_75
                || template == MailTemplate.SLA_WARNING_90
                || template == MailTemplate.ESCALATION_HANDLER
                || template == MailTemplate.ESCALATION_CITIZEN;
        if (isSlaAlert) {
            return !Boolean.FALSE.equals(prefs.get("slaAlerts"));
        }
        return !Boolean.FALSE.equals(prefs.get("emailUpdates"));
    }

    private String buildInAppTitle(MailTemplate template, String ticketNo) {
        return switch (template) {
            case COMPLAINT_AWAITING_ASSIGNMENT -> "Awaiting assignment: " + ticketNo;
            case COMPLAINT_ASSIGNED -> "Ticket assigned: " + ticketNo;
            case WORK_COMPLETED_REVIEW -> "Work ready for review: " + ticketNo;
            case DEPARTMENT_UPDATE -> "Department update: " + ticketNo;
            case AWAITING_INFO -> "Clarification needed: " + ticketNo;
            case RETURNED_FOR_REWORK -> "Returned for follow-up: " + ticketNo;
            case RESOLVED -> "Complaint resolved: " + ticketNo;
            case REJECTED -> "Complaint rejected: " + ticketNo;
            case SLA_WARNING_75 -> "SLA 75% warning: " + ticketNo;
            case SLA_WARNING_90 -> "SLA 90% urgent warning: " + ticketNo;
            case ESCALATION_HANDLER -> "Escalated ticket: " + ticketNo;
            case ESCALATION_CITIZEN -> "Complaint escalated: " + ticketNo;
            default -> "Ticket update: " + ticketNo;
        };
    }

    private String buildInAppMessage(MailTemplate template, String ticketNo, ComplaintStatus citizenStatus) {
        return "Ticket " + ticketNo + " status updated to " + citizenStatus.name() + ".";
    }
}
