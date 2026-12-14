package com.civic.complaints.controller;

import com.civic.complaints.dto.admin.WardDtos.WardLookupDto;
import com.civic.complaints.dto.admin.WardDtos.WardSummaryDto;
import com.civic.complaints.service.admin.WardAdminService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/wards")
@RequiredArgsConstructor
@Validated
@Tag(name = "Wards", description = "Authenticated read and spatial lookup access to municipal wards")
public class WardController {

    private final WardAdminService wardAdminService;

    @GetMapping
    @PreAuthorize("@accessPolicy.canReadMasterData()")
    @Operation(summary = "List active municipal wards (id, wardNumber, name, ULB; cached; no geometry)")
    public ResponseEntity<List<WardSummaryDto>> listActive() {
        return ResponseEntity.ok(wardAdminService.listActiveSummariesCached());
    }

    @GetMapping("/lookup")
    @PreAuthorize("@accessPolicy.canReadMasterData()")
    @Operation(summary = "Resolve active municipal ward and ULB containing (lat, lng), falling back to protected Ward 99")
    public ResponseEntity<WardLookupDto> lookup(
            @RequestParam @DecimalMin(value = "-90.0", message = "lat must be >= -90") @DecimalMax(value = "90.0", message = "lat must be <= 90") double lat,
            @RequestParam @DecimalMin(value = "-180.0", message = "lng must be >= -180") @DecimalMax(value = "180.0", message = "lng must be <= 180") double lng) {
        return ResponseEntity.ok(wardAdminService.lookupByCoordinates(lat, lng));
    }
}
