package com.shadowfit.controller;

import com.shadowfit.dto.verdict.VerdictReportDto;
import com.shadowfit.dto.verdict.VerdictReportRequestDto;
import com.shadowfit.global.security.auth.CustomUserDetails;
import com.shadowfit.service.verdict.VerdictReportService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "판정 오류 신고", description = "리포트의 회차 판정이 틀렸다고 알린다 (docs/decisions/verdict-report.md)")
@RestController
@RequestMapping("/reports/session/{sessionId}/verdict-reports")
@RequiredArgsConstructor
public class VerdictReportController {

    private final VerdictReportService verdictReportService;

    @Operation(summary = "이 세션에서 내가 보낸 판정 오류 신고")
    @GetMapping
    public ResponseEntity<List<VerdictReportDto>> mine(@PathVariable Long sessionId,
                                                       @AuthenticationPrincipal CustomUserDetails userDetails) {
        return ResponseEntity.ok(verdictReportService.mine(userDetails.getMember().getId(), sessionId));
    }

    @Operation(summary = "판정 오류 신고 (같은 회차에 다시 보내면 이유만 바뀐다)",
            description = "리포트에 없는 회차 404(VR001), 관리자가 이미 확인한 회차 409(VR002), 회차 종류와 안 맞는 이유 400(VR003).")
    @PostMapping
    public ResponseEntity<VerdictReportDto> report(@PathVariable Long sessionId,
                                                   @Valid @RequestBody VerdictReportRequestDto request,
                                                   @AuthenticationPrincipal CustomUserDetails userDetails) {
        return ResponseEntity.ok(verdictReportService.report(userDetails.getMember().getId(), sessionId, request));
    }
}
