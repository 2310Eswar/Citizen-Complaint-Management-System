package com.civic.complaints.controller;

import com.civic.complaints.dto.complaint.CommentDtos.CommentDto;
import com.civic.complaints.dto.complaint.CommentDtos.CreateCommentRequest;
import com.civic.complaints.service.workflow.ComplaintCommentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.UUID;

@RestController
@RequestMapping("/api/complaints")
@RequiredArgsConstructor
@Tag(name = "Complaints (Citizen & Attachments)")
public class ComplaintCommentController {

    private final ComplaintCommentService commentService;

    @PostMapping(value = "/{id}/comments", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Add a PUBLIC comment or officer INTERNAL note (JSON); citizen reply during AWAITING_INFO resumes IN_PROGRESS")
    public CommentDto addJsonComment(
            @PathVariable UUID id,
            @RequestBody @Valid CreateCommentRequest payload) {
        return commentService.addComment(id, payload, null);
    }

    @PostMapping(value = "/{id}/comments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Add a PUBLIC/INTERNAL comment with an optional photo attachment")
    public CommentDto addMultipartComment(
            @PathVariable UUID id,
            @RequestPart("payload") @Valid CreateCommentRequest payload,
            @RequestPart(value = "file", required = false) MultipartFile file) {
        return commentService.addComment(id, payload, file);
    }
}
