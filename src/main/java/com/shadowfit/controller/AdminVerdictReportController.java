package com.shadowfit.controller;

import com.shadowfit.dto.common.PageResponse;
import com.shadowfit.dto.verdict.AdminVerdictReportDto;
import com.shadowfit.dto.verdict.VerdictLabelExportDto;
import com.shadowfit.dto.verdict.VerdictReviewRequestDto;
import com.shadowfit.global.security.auth.CustomUserDetails;
import com.shadowfit.model.verdict.VerdictReportStatus;
import com.shadowfit.service.verdict.VerdictLabelExporter;
import com.shadowfit.service.verdict.VerdictReportService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "관리자 - 판정 오류 신고", description = "신고를 확인해 정답을 정하고 라벨로 내보낸다 (운영자 전용)")
@RestController
@RequestMapping("/admin/verdict-reports")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class AdminVerdictReportController {

    private final VerdictReportService verdictReportService;
    private final VerdictLabelExporter labelExporter;

    @Operation(summary = "판정 오류 신고 목록", description = "OPEN(기본)은 오래 기다린 것부터, REVIEWED 는 최근에 확인한 것부터.")
    @GetMapping
    public ResponseEntity<PageResponse<AdminVerdictReportDto>> list(
            @RequestParam(defaultValue = "OPEN") VerdictReportStatus status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(verdictReportService.list(status, page, size));
    }

    @Operation(summary = "정답 정하기 (다시 정하면 덮어쓴다)", description = "없는 신고 404(VR004).")
    @PutMapping("/{id}/truth")
    public ResponseEntity<Void> review(@PathVariable Long id, @Valid @RequestBody VerdictReviewRequestDto request,
                                       @AuthenticationPrincipal CustomUserDetails admin) {
        verdictReportService.review(id, request.truth(), admin.getMember().getEmail());
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "라벨 내보내기", description = "정답을 정한 신고만 accuracy_report.py 의 labels.csv·results.csv 내용으로 준다.")
    @GetMapping("/labels")
    public ResponseEntity<VerdictLabelExportDto> labels() {
        return ResponseEntity.ok(labelExporter.export());
    }
}
