package com.civic.complaints.controller;

import com.civic.complaints.dto.admin.PageResponse;
import com.civic.complaints.dto.complaint.ComplaintDetailDto.AttachmentMetadataDto;
import com.civic.complaints.dto.officer.OfficerWorkflowDtos.*;
import com.civic.complaints.entity.AttachmentType;
import com.civic.complaints.entity.ComplaintStatus;
import com.civic.complaints.entity.PriorityLevel;
import com.civic.complaints.service.workflow.OfficerWorkflowService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/officer")
@RequiredArgsConstructor
@PreAuthorize("@accessPolicy.isOfficerOrAdmin()")
@Tag(name = "Officer Workflow", description = "Scoped officer queue, state-machine lifecycle actions, AFTER photo uploads, reassignment, and summary badges")
public class OfficerWorkflowController {

    private final OfficerWorkflowService workflowService;

    @GetMapping("/complaints")
    @Operation(summary = "List scoped root complaints in the officer queue (default sort slaDueAt asc)")
    public PageResponse<OfficerQueueItemDto> listQueue(
            @RequestParam(required = false) ComplaintStatus status,
            @RequestParam(required = false) PriorityLevel priority,
            @RequestParam(required = false) UUID wardId,
            @RequestParam(required = false) UUID categoryId,
            @RequestParam(required = false) Integer escalationLevel,
            @RequestParam(required = false) Boolean assignedToMe,
            @RequestParam(required = false) Boolean escalatedToMe,
            @RequestParam(required = false) Boolean unassignedQueue,
            @RequestParam(required = false) String ticketNo,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "slaDueAt") String sortBy,
            @RequestParam(defaultValue = "asc") String direction) {
        return workflowService.listQueue(
                status, priority, wardId, categoryId, escalationLevel,
                assignedToMe, escalatedToMe, unassignedQueue, ticketNo, page, size, sortBy, direction);
    }

    @GetMapping("/complaints/{id}")
    @Operation(summary = "Get scoped officer complaint detail with masked PII policy, timeline, attachments, and comments")
    public OfficerComplaintDetailDto getDetail(@PathVariable UUID id) {
        return workflowService.getDetail(id);
    }

    @PostMapping("/complaints/{id}/assign")
    @Operation(summary = "Assign complaint to a same-department Field Officer (Department Head, escalated L3, or break-glass Super Admin)")
    public OfficerComplaintDetailDto assign(
            @PathVariable UUID id,
            @RequestBody @Valid AssignComplaintRequest req) {
        return workflowService.assign(id, req);
    }

    @PostMapping("/complaints/{id}/accept")
    @Operation(summary = "Accept assigned complaint into IN_PROGRESS (assigned Field Officer only)")
    public OfficerComplaintDetailDto accept(
            @PathVariable UUID id,
            @RequestBody(required = false) @Valid AcceptComplaintRequest req) {
        return workflowService.accept(id, req);
    }

    @PostMapping("/complaints/{id}/flag-needs-info")
    @Operation(summary = "Field Officer raises an internal clarification flag for Department Head review")
    public OfficerComplaintDetailDto flagNeedsInfo(
            @PathVariable UUID id,
            @RequestBody @Valid FlagNeedsInfoRequest req) {
        return workflowService.flagNeedsInfo(id, req);
    }

    @PostMapping("/complaints/{id}/complete")
    @Operation(summary = "Assigned Field Officer completes work with AFTER photo and completion report -> AWAITING_WARD_REVIEW (or AWAITING_REVIEW)")
    public OfficerComplaintDetailDto completeWork(
            @PathVariable UUID id,
            @RequestBody(required = false) @Valid CompleteWorkRequest req) {
        return workflowService.completeWork(id, req);
    }

    @PostMapping("/complaints/{id}/forward-to-head")
    @Operation(summary = "Ward Head reviews field visit update and forwards to Department Head -> AWAITING_REVIEW")
    public OfficerComplaintDetailDto forwardToHead(
            @PathVariable UUID id,
            @RequestBody @Valid ForwardToHeadRequest req) {
        return workflowService.forwardToHead(id, req);
    }

    @PostMapping("/complaints/{id}/send-info-request")
    @Operation(summary = "Department Head (or L3 escalated Commissioner) requests citizen clarification and pauses SLA")
    public OfficerComplaintDetailDto sendInfoRequest(
            @PathVariable UUID id,
            @RequestBody @Valid RequestInfoRequest req) {
        return workflowService.sendInfoRequest(id, req);
    }

    @PostMapping("/complaints/{id}/request-info")
    @Operation(summary = "Alias for send-info-request: Department Head requests citizen clarification and pauses SLA")
    public OfficerComplaintDetailDto requestInfo(
            @PathVariable UUID id,
            @RequestBody @Valid RequestInfoRequest req) {
        return workflowService.sendInfoRequest(id, req);
    }

    @PostMapping("/complaints/{id}/publish-update")
    @Operation(summary = "Department Head (or L3 escalated Commissioner) publishes a citizen-facing progress update")
    public OfficerComplaintDetailDto publishUpdate(
            @PathVariable UUID id,
            @RequestBody @Valid PublishUpdateRequest req) {
        return workflowService.publishUpdate(id, req);
    }

    @PostMapping("/complaints/{id}/approve-resolution")
    @Operation(summary = "Department Head (or L3 escalated Commissioner) approves work into RESOLVED and releases selected AFTER photos")
    public OfficerComplaintDetailDto approveResolution(
            @PathVariable UUID id,
            @RequestBody @Valid ApproveResolutionRequest req) {
        return workflowService.approveResolution(id, req);
    }

    @PostMapping("/complaints/{id}/return-for-rework")
    @Operation(summary = "Department Head (or L3 escalated Commissioner) returns work to Field Officer with internal feedback")
    public OfficerComplaintDetailDto returnForRework(
            @PathVariable UUID id,
            @RequestBody @Valid ReturnForReworkRequest req) {
        return workflowService.returnForRework(id, req);
    }

    @PostMapping("/complaints/{id}/resolve")
    @Operation(summary = "Legacy resolve alias delegating to approve-resolution (Department Head or L3 escalated Commissioner)")
    public OfficerComplaintDetailDto resolve(
            @PathVariable UUID id,
            @RequestBody @Valid ResolveComplaintRequest req) {
        return workflowService.approveResolution(id, ApproveResolutionRequest.builder()
                .remarks(req.getRemarks())
                .version(req.getVersion())
                .build());
    }

    @PostMapping("/complaints/{id}/reject")
    @Operation(summary = "Reject complaint with mandatory remarks (Department Head or L3 escalated Commissioner)")
    public OfficerComplaintDetailDto reject(
            @PathVariable UUID id,
            @RequestBody @Valid RejectComplaintRequest req) {
        return workflowService.reject(id, req);
    }

    @PostMapping("/complaints/{id}/reassign")
    @Operation(summary = "Reassign complaint to an active same-department Field Officer (Department Head, ward L1 Supervisor, or L3 escalated Commissioner)")
    public OfficerComplaintDetailDto reassign(
            @PathVariable UUID id,
            @RequestBody @Valid ReassignComplaintRequest req) {
        return workflowService.reassign(id, req);
    }

    @PostMapping(value = "/complaints/{id}/attachments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Upload up to 3 AFTER resolution photos through the validated image pipeline")
    public List<AttachmentMetadataDto> uploadAfterAttachments(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "AFTER") AttachmentType type,
            @RequestPart("files") List<MultipartFile> files) {
        return workflowService.uploadAfterAttachments(id, type, files);
    }

    @GetMapping("/reassignment-candidates")
    @Operation(summary = "List active eligible officers for reassigning a complaint (Level 1+ in scope or Admin; no contact PII)")
    public List<ReassignmentCandidateDto> listReassignmentCandidates(@RequestParam UUID complaintId) {
        return workflowService.listReassignmentCandidates(complaintId);
    }

    @GetMapping("/dashboard-summary")
    @Operation(summary = "Get scoped complaint counts grouped by status and SLA urgency bucket")
    public DashboardSummaryDto getDashboardSummary() {
        return workflowService.getDashboardSummary();
    }
}
