package com.shadowfit.controller;

import com.shadowfit.dto.common.PageResponse;
import com.shadowfit.dto.moderation.AdminReportTargetDto;
import com.shadowfit.dto.moderation.ModerationActionDto;
import com.shadowfit.dto.moderation.ModerationRequestDto;
import com.shadowfit.global.security.auth.CustomUserDetails;
import com.shadowfit.model.moderation.ReportStatus;
import com.shadowfit.model.moderation.ReportTargetType;
import com.shadowfit.service.moderation.AdminModerationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "관리자 - 신고", description = "신고된 대상 검토·삭제·복구, 조치 기록 (운영자 전용, 문서 40 R2·R4)")
@RestController
@RequestMapping("/admin")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class AdminModerationController {

    private final AdminModerationService moderationService;

    @Operation(summary = "신고된 대상 목록", description = "신고를 대상 단위로 묶었다. 첫 신고가 오래된 것부터. status 기본 OPEN(검토 대기).")
    @GetMapping("/reports")
    public ResponseEntity<PageResponse<AdminReportTargetDto>> targets(
            @RequestParam(defaultValue = "OPEN") ReportStatus status,
            @RequestParam(required = false) ReportTargetType targetType,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(moderationService.targets(status, targetType, page, size));
    }

    @Operation(summary = "삭제", description = "글·응원을 모두에게서 지우고(복구 가능) 검토 대기 신고를 «조치함» 으로 닫는다. MEMBER 는 400(RP003).")
    @PostMapping("/reports/targets/{targetType}/{targetId}/remove")
    public ResponseEntity<Void> remove(@PathVariable ReportTargetType targetType, @PathVariable Long targetId,
                                       @Valid @RequestBody(required = false) ModerationRequestDto body,
                                       @AuthenticationPrincipal CustomUserDetails admin) {
        moderationService.remove(targetType, targetId, admin.getMember().getEmail(), body == null ? null : body.reason());
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "복구·기각", description = "숨김을 풀고 검토 대기 신고를 «기각» 으로 닫는다. MEMBER 는 기각만.")
    @PostMapping("/reports/targets/{targetType}/{targetId}/restore")
    public ResponseEntity<Void> restore(@PathVariable ReportTargetType targetType, @PathVariable Long targetId,
                                        @Valid @RequestBody(required = false) ModerationRequestDto body,
                                        @AuthenticationPrincipal CustomUserDetails admin) {
        moderationService.restore(targetType, targetId, admin.getMember().getEmail(), body == null ? null : body.reason());
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "조치 기록", description = "누가·언제·무엇을. 대상으로 좁힐 수 있다. 최근 것부터.")
    @GetMapping("/moderation-actions")
    public ResponseEntity<PageResponse<ModerationActionDto>> actions(
            @RequestParam(required = false) ReportTargetType targetType,
            @RequestParam(required = false) Long targetId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(moderationService.actions(targetType, targetId, page, size));
    }
}
