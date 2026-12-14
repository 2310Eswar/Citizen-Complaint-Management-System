package com.civic.complaints.dto.admin;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
@Schema(description = "Optimistic lock version payload for deactivate/reactivate actions")
public class VersionedActionRequest {

    @NotNull(message = "Version is required for optimistic locking")
    private Integer version;
}
