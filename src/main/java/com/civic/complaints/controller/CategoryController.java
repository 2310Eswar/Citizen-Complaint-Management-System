package com.civic.complaints.controller;

import com.civic.complaints.dto.admin.CategoryDtos.CategoryDto;
import com.civic.complaints.service.admin.CategoryAdminService;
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
import java.util.UUID;

@RestController
@RequestMapping("/api/categories")
@RequiredArgsConstructor
@Tag(name = "Categories", description = "Authenticated read access to active complaint categories")
public class CategoryController {

    private final CategoryAdminService categoryAdminService;

    @GetMapping
    @PreAuthorize("@accessPolicy.canReadMasterData()")
    @Operation(summary = "List active complaint categories (cached; accessible by Citizens, Officers, and Admins)")
    public ResponseEntity<List<CategoryDto>> listActive(@RequestParam(required = false) UUID departmentId) {
        return ResponseEntity.ok(categoryAdminService.listActiveCached(departmentId));
    }
}
