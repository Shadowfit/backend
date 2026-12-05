package com.shadowfit.controller;

import com.shadowfit.dto.moderation.ReportRequestDto;
import com.shadowfit.global.security.auth.CustomUserDetails;
import com.shadowfit.service.moderation.ContentReportService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "신고", description = "피드 글·응원·사용자 신고(문서 40 R1·R2)")
@RestController
@RequestMapping("/reports")
@RequiredArgsConstructor
public class ContentReportController {

    private final ContentReportService reportService;

    @Operation(summary = "신고 (멱등)",
            description = "신고한 사람에게는 바로 안 보인다. 서로 다른 3명이 신고하면 모두에게 숨기고 관리자 검토를 기다린다(사용자 신고는 검토만). "
                    + "다시 신고해도 204. 자기 자신·내 글 400(RP001), 작성자가 없는 글 400(RP002), 볼 수 없는 대상 404(RP004).")
    @PostMapping
    public ResponseEntity<Void> report(@Valid @RequestBody ReportRequestDto request,
                                       @AuthenticationPrincipal CustomUserDetails userDetails) {
        reportService.report(userDetails.getMember().getId(), request);
        return ResponseEntity.noContent().build();
    }
}
