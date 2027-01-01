package com.shadowfit.controller;

import com.shadowfit.dto.admin.DailyLogAuditDto;
import com.shadowfit.dto.admin.DailyLogFixRequestDto;
import com.shadowfit.dto.admin.DerivedValueFixResultDto;
import com.shadowfit.dto.admin.SessionValueAuditDto;
import com.shadowfit.dto.admin.SessionValueFixRequestDto;
import com.shadowfit.global.security.auth.CustomUserDetails;
import com.shadowfit.service.audit.DerivedValueAuditService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

@Tag(name = "관리자 - 합계값 대조", description = "저장해 둔 점수·세트·일지 합계가 원본과 맞는지 보고, 고른 것만 다시 계산 (운영자 전용, #1410)")
@RestController
@RequestMapping("/admin/derived-values")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class AdminDerivedValueController {

    private final DerivedValueAuditService auditService;

    @Operation(summary = "세션 값 미리 보기", description = "바꾸지 않는다. 좌표가 남은 세션만 id 순으로 최대 100개. nextAfterId 가 null 이 될 때까지 이어서 부른다.")
    @GetMapping("/sessions")
    public ResponseEntity<SessionValueAuditDto> sessions(@RequestParam(defaultValue = "0") long afterId,
                                                         @RequestParam(defaultValue = "100") int limit) {
        return ResponseEntity.ok(auditService.auditSessions(afterId, limit));
    }

    @Operation(summary = "일지 합계 미리 보기", description = "바꾸지 않는다. from·to 포함 최대 92일, 결과 최대 100건.")
    @GetMapping("/daily-logs")
    public ResponseEntity<DailyLogAuditDto> dailyLogs(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return ResponseEntity.ok(auditService.auditDailyLogs(from, to));
    }

    @Operation(summary = "고른 세션 다시 계산", description = "최대 100개. 하나씩 저장하며 다시 실행해도 결과가 같다. 바뀐 값은 기록에 남는다.")
    @PostMapping("/sessions/recalculate")
    public ResponseEntity<DerivedValueFixResultDto> fixSessions(@Valid @RequestBody SessionValueFixRequestDto request,
                                                                @AuthenticationPrincipal CustomUserDetails admin) {
        return ResponseEntity.ok(auditService.fixSessions(request.sessionIds(), admin.getMember().getEmail()));
    }

    @Operation(summary = "고른 일지 다시 계산", description = "최대 100개. 남은 완료 세션으로 시간·칼로리를 다시 센다.")
    @PostMapping("/daily-logs/recalculate")
    public ResponseEntity<DerivedValueFixResultDto> fixDailyLogs(@Valid @RequestBody DailyLogFixRequestDto request,
                                                                 @AuthenticationPrincipal CustomUserDetails admin) {
        return ResponseEntity.ok(auditService.fixDailyLogs(request.days(), admin.getMember().getEmail()));
    }
}
