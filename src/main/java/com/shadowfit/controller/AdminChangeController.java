package com.shadowfit.controller;

import com.shadowfit.dto.admin.AdminChangeDto;
import com.shadowfit.dto.admin.AdminChangeReasonDto;
import com.shadowfit.dto.common.PageResponse;
import com.shadowfit.service.admin.AdminChangeService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "관리자 - 변경 이력", description = "관리자 웹에서 바꾼 판정 설정의 이력 (운영자 전용, #1474)")
@RestController
@RequestMapping("/admin/changes")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class AdminChangeController {

    private final AdminChangeService adminChangeService;

    @Operation(summary = "판정 설정 변경 이력", description = "최근 것부터. 판정 기준, AI 분석 켜기·끄기, 기준 동작을 바꾼 것이 남는다.")
    @GetMapping
    public ResponseEntity<PageResponse<AdminChangeDto>> list(@RequestParam(defaultValue = "0") int page,
                                                             @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(adminChangeService.list(page, size));
    }

    @Operation(summary = "바꾼 이유 적기", description = "급하게 바꾼 것은 나중에 적는다. 다시 적으면 덮어쓴다. 없는 기록 404(AC001).")
    @PutMapping("/{id}/reason")
    public ResponseEntity<Void> writeReason(@PathVariable Long id, @Valid @RequestBody AdminChangeReasonDto request) {
        adminChangeService.writeReason(id, request.reason());
        return ResponseEntity.noContent().build();
    }
}
