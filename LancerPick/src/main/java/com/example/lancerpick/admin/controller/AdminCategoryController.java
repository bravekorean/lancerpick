package com.example.lancerpick.admin.controller;

import com.example.lancerpick.admin.dto.AdminCategoryRequest;
import com.example.lancerpick.admin.dto.AdminCategoryResponse;
import com.example.lancerpick.admin.service.AdminCategoryService;
import com.example.lancerpick.common.security.CurrentMemberId;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 관리자 카테고리 관리. /api/admin/** 는 SecurityConfig에서 ROLE_ADMIN만 통과하고, Service가 DB 역할을 다시 확인한다. */
@RestController
@RequestMapping("/api/admin/categories")
@RequiredArgsConstructor
public class AdminCategoryController {
    private final AdminCategoryService categories;
    private final CurrentMemberId currentMemberId;

    @GetMapping
    public ResponseEntity<List<AdminCategoryResponse>> list(Authentication authentication) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(categories.list(currentMemberId.require(authentication)));
    }

    @PostMapping
    public ResponseEntity<AdminCategoryResponse> create(
            Authentication authentication, @Valid @RequestBody AdminCategoryRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(categories.create(currentMemberId.require(authentication), request));
    }

    @PatchMapping("/{id}")
    public ResponseEntity<AdminCategoryResponse> update(
            Authentication authentication, @PathVariable String id, @Valid @RequestBody AdminCategoryRequest request) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(categories.update(currentMemberId.require(authentication), id, request));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(Authentication authentication, @PathVariable String id) {
        categories.delete(currentMemberId.require(authentication), id);
        return ResponseEntity.noContent().build();
    }
}
