package com.civic.complaints.controller;

import com.civic.complaints.dto.admin.PageResponse;
import com.civic.complaints.dto.complaint.ComplaintDetailDto;
import com.civic.complaints.dto.complaint.ComplaintSubmissionResponse;
import com.civic.complaints.dto.complaint.ComplaintSummaryDto;
import com.civic.complaints.dto.complaint.CreateComplaintRequest;
import com.civic.complaints.dto.complaint.NearbyCandidateDto;
import com.civic.complaints.entity.ComplaintStatus;
import com.civic.complaints.security.UserPrincipal;
import com.civic.complaints.service.complaint.AttachmentService;
import com.civic.complaints.service.complaint.AttachmentService.AuthorizedAttachmentBinary;
import com.civic.complaints.service.complaint.ComplaintQueryService;
import com.civic.complaints.service.complaint.ComplaintSubmissionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@RestController
@RequestMapping("/api/complaints")
@RequiredArgsConstructor
@Tag(name = "Complaints (Citizen & Attachments)", description = "Complaint submission, nearby duplicate check, citizen queries, and authorized attachment streaming")
public class ComplaintController {

    private final ComplaintSubmissionService submissionService;
    private final ComplaintQueryService queryService;
    private final AttachmentService attachmentService;

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("@accessPolicy.isCitizen()")
    @Operation(summary = "Submit a citizen complaint with up to 3 verified photos (JPEG, PNG, WEBP)")
    public ResponseEntity<ComplaintSubmissionResponse> submitComplaint(
            @RequestPart("payload") @Valid CreateComplaintRequest payload,
            @RequestPart(value = "files", required = false) List<MultipartFile> files,
            @RequestHeader(value = "Idempotency-Key", required = false)
            @Parameter(description = "Optional UUID for 24-hour idempotent submission replay") String idempotencyKey,
            @AuthenticationPrincipal UserPrincipal principal) {

        ComplaintSubmissionResponse response = submissionService.submitComplaint(payload, files, idempotencyKey, principal);
        String httpDate = DateTimeFormatter.RFC_1123_DATE_TIME
                .withZone(ZoneOffset.UTC)
                .format(response.getServerTime());

        return ResponseEntity.status(HttpStatus.CREATED)
                .header(HttpHeaders.DATE, httpDate)
                .body(response);
    }

    @GetMapping("/nearby")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Check privacy-safe open nearby complaint candidates within 50 m before submission")
    public List<NearbyCandidateDto> nearby(
            @RequestParam Double lat,
            @RequestParam Double lon,
            @RequestParam UUID categoryId,
            @AuthenticationPrincipal UserPrincipal principal) {
        return queryService.findNearbyCandidates(lat, lon, categoryId, principal);
    }

    @GetMapping
    @PreAuthorize("@accessPolicy.isCitizen()")
    @Operation(summary = "List authenticated citizen's own complaints (paginated, filterable by status and ticketNo)")
    public PageResponse<ComplaintSummaryDto> listMyComplaints(
            @RequestParam(required = false) ComplaintStatus status,
            @RequestParam(required = false) String ticketNo,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "createdAt") String sortBy,
            @RequestParam(defaultValue = "desc") String direction,
            @AuthenticationPrincipal UserPrincipal principal) {
        return queryService.listMyComplaints(principal.getId(), status, ticketNo, page, size, sortBy, direction);
    }

    @GetMapping("/{id}")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Get complaint detail, timeline, attachments metadata, and SLA status (owner, linked reporter via parent, or scoped officer/admin)")
    public ComplaintDetailDto getComplaintDetail(
            @PathVariable UUID id,
            @AuthenticationPrincipal UserPrincipal principal) {
        return queryService.getComplaintDetail(id, principal);
    }

    @GetMapping("/{id}/attachments/{attachmentId}")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Stream sanitized full or 480px WebP thumbnail attachment image through AccessPolicy")
    public ResponseEntity<byte[]> getAttachment(
            @PathVariable UUID id,
            @PathVariable UUID attachmentId,
            @RequestParam(defaultValue = "full") String variant) {

        AuthorizedAttachmentBinary binary = attachmentService.loadAuthorizedAttachment(id, attachmentId, variant);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(binary.mimeType()))
                .header("X-Content-Type-Options", "nosniff")
                .cacheControl(CacheControl.maxAge(300, TimeUnit.SECONDS).cachePrivate())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.inline().filename(binary.safeDownloadFilename()).build().toString())
                .body(binary.content());
    }
}
