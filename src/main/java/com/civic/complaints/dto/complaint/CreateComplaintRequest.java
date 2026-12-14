package com.civic.complaints.dto.complaint;

import com.civic.complaints.entity.AddressSource;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "JSON part ('payload') of POST /api/complaints multipart submission")
public class CreateComplaintRequest {

    @NotNull(message = "Category ID is required")
    @Schema(description = "Active complaint category UUID", requiredMode = Schema.RequiredMode.REQUIRED)
    private UUID categoryId;

    @NotBlank(message = "Description is required")
    @Schema(description = "Plain-text complaint description (10-2000 Unicode characters, HTML stripped)",
            requiredMode = Schema.RequiredMode.REQUIRED, minLength = 10, maxLength = 2000)
    private String description;

    @NotNull(message = "Latitude is required")
    @Schema(description = "WGS84 latitude within the supported service area", example = "13.0827",
            requiredMode = Schema.RequiredMode.REQUIRED)
    private Double latitude;

    @NotNull(message = "Longitude is required")
    @Schema(description = "WGS84 longitude within the supported service area", example = "80.2707",
            requiredMode = Schema.RequiredMode.REQUIRED)
    private Double longitude;

    @Schema(description = "Optional GPS horizontal accuracy in meters", example = "12.5")
    private Double accuracyMeters;

    @Schema(description = "Optional human-readable location address")
    private String address;

    @Builder.Default
    @Schema(description = "Origin of the address text", defaultValue = "MANUAL")
    private AddressSource addressSource = AddressSource.MANUAL;

    @Builder.Default
    @Schema(description = "Hide reporter identity from non-owner views", defaultValue = "false")
    private boolean isAnonymous = false;
}
