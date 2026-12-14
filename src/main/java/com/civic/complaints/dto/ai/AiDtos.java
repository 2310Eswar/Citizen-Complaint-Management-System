package com.civic.complaints.dto.ai;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

public final class AiDtos {

    private AiDtos() {
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class ChatTurn {
        @Size(max = 16)
        private String role;

        @NotBlank(message = "History message cannot be blank")
        @Size(max = 2000, message = "History message must be 2000 characters or fewer")
        private String text;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class DescribeAssistRequest {
        @NotBlank(message = "Message is required")
        @Size(max = 2000, message = "Message must be 2000 characters or fewer")
        private String message;

        @Size(max = 160)
        private String categoryName;

        @Size(max = 500)
        private String address;

        @Size(max = 160)
        private String wardLabel;

        @Size(max = 2000, message = "Current description must be 2000 characters or fewer")
        private String currentDescription;

        @Size(max = 10)
        private String language;

        @Valid
        @Size(max = 10, message = "At most 10 previous chat messages are allowed")
        private List<ChatTurn> history;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class DescribeAssistResponse {
        private String reply;
        private String suggestedDescription;
        private boolean blocked;
    }
}
