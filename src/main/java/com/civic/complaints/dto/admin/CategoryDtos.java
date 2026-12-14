package com.civic.complaints.dto.admin;

import com.civic.complaints.entity.PriorityLevel;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Builder;
import lombok.Data;

import java.time.Instant;
import java.util.UUID;

public final class CategoryDtos {

    private CategoryDtos() {}

    @Data
    @Builder
    @Schema(description = "Complaint category record")
    public static class CategoryDto {
        private UUID id;
        private UUID departmentId;
        private String departmentName;
        private String name;
        private PriorityLevel defaultPriority;
        private boolean isActive;
        private Integer version;
        private Instant createdAt;
        private Instant updatedAt;
    }

    @Data
    @Schema(description = "Create category payload (automatically generates 4 SLA policies)")
    public static class CreateCategoryRequest {
        @NotNull(message = "Department ID is required")
        private UUID departmentId;

        @NotBlank(message = "Category name is required")
        @Size(min = 2, max = 100, message = "Category name must be between 2 and 100 characters")
        private String name;

        @NotNull(message = "Default priority is required")
        private PriorityLevel defaultPriority;
    }

    @Data
    @Schema(description = "Update category payload")
    public static class UpdateCategoryRequest {
        @NotNull(message = "Department ID is required")
        private UUID departmentId;

        @NotBlank(message = "Category name is required")
        @Size(min = 2, max = 100, message = "Category name must be between 2 and 100 characters")
        private String name;

        @NotNull(message = "Default priority is required")
        private PriorityLevel defaultPriority;

        @NotNull(message = "Version is required for optimistic locking")
        private Integer version;
    }
}
