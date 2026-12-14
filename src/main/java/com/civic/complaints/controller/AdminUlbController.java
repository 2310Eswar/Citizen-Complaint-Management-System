package com.civic.complaints.controller;

import com.civic.complaints.dto.admin.WardDtos.UlbSummaryDto;
import com.civic.complaints.service.admin.WardAdminService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/admin/ulbs")
@RequiredArgsConstructor
@PreAuthorize("@accessPolicy.canManageMasterData()")
@Tag(name = "Admin ULBs", description = "Urban Local Bodies (ULBs) and districts directory for Tamil Nadu municipal wards")
public class AdminUlbController {

    private final WardAdminService wardAdminService;

    @GetMapping
    @Operation(summary = "List active ULBs optionally filtered by district or search query")
    public ResponseEntity<List<UlbSummaryDto>> list(
            @RequestParam(required = false) String district,
            @RequestParam(required = false) String q) {
        return ResponseEntity.ok(wardAdminService.listUlbs(district, q));
    }

    @GetMapping("/districts")
    @Operation(summary = "List distinct districts that have active ULBs")
    public ResponseEntity<List<String>> districts() {
        return ResponseEntity.ok(wardAdminService.listDistricts());
    }
}
