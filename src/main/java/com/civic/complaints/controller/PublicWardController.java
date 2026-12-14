package com.civic.complaints.controller;

import com.civic.complaints.service.admin.WardAdminService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.UUID;

@RestController
@RequestMapping("/api/public/wards")
@RequiredArgsConstructor
@Tag(name = "Public Wards", description = "Simplified municipal ward GeoJSON boundaries for map overlays")
public class PublicWardController {

    private final WardAdminService wardAdminService;

    @GetMapping(value = "/boundaries", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Get simplified GeoJSON FeatureCollection of all active ward boundaries (optionally filtered by ULB or district)")
    public ResponseEntity<String> listBoundaries(
            @RequestParam(name = "ulb_id", required = false) UUID ulbIdSnake,
            @RequestParam(required = false) UUID ulbId,
            @RequestParam(name = "ulb_code", required = false) String ulbCode,
            @RequestParam(required = false) String district) {
        UUID effectiveUlbId = ulbId != null ? ulbId : ulbIdSnake;
        String json = wardAdminService.getPublicWardBoundariesGeoJson(effectiveUlbId, ulbCode, district);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(Duration.ofMinutes(5)).cachePublic())
                .contentType(MediaType.APPLICATION_JSON)
                .body(json);
    }
}
