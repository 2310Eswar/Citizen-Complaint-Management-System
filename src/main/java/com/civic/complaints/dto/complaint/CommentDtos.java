package com.civic.complaints.dto.complaint;

import com.civic.complaints.entity.CommentKind;
import com.civic.complaints.entity.CommentVisibility;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

public final class CommentDtos {

    private CommentDtos() {}

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Request payload for posting a public comment or officer internal note")
    public static class CreateCommentRequest {

        @NotBlank(message = "Comment body is required")
        @Size(min = 1, max = 1000, message = "Comment body must be between 1 and 1000 characters")
        @Schema(description = "Plain-text comment body (1-1000 chars)", requiredMode = Schema.RequiredMode.REQUIRED)
        private String body;

        @Builder.Default
        @Schema(description = "Visibility scope; citizens may only post PUBLIC", defaultValue = "PUBLIC")
        private CommentVisibility visibility = CommentVisibility.PUBLIC;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Privacy-safe complaint comment entry")
    public static class CommentDto {
        private UUID id;
        private UUID complaintId;
        private String authorRoleLabel;
        private String message;
        private CommentVisibility visibility;
        private CommentKind commentKind;
        private boolean citizenReply;
        private UUID attachmentId;
        private Instant createdAt;
    }
}
