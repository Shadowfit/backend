package com.shadowfit.controller;

import com.shadowfit.dto.common.PageResponse;
import com.shadowfit.dto.inquiry.AdminInquiryDto;
import com.shadowfit.dto.inquiry.InquiryAnswerRequestDto;
import com.shadowfit.dto.inquiry.InquiryCauseStatsDto;
import com.shadowfit.dto.inquiry.InquiryTriageDto;
import com.shadowfit.global.security.auth.CustomUserDetails;
import com.shadowfit.model.inquiry.InquiryStatus;
import com.shadowfit.service.inquiry.InquiryService;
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

import java.time.YearMonth;

@Tag(name = "관리자 - 문의", description = "1:1 문의 목록과 답변 (운영자 전용, 문서 42)")
@RestController
@RequestMapping("/admin/inquiries")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class AdminInquiryController {

    private final InquiryService inquiryService;

    @Operation(summary = "문의 목록", description = "OPEN(기본)은 오래 기다린 것부터, ANSWERED 는 최근에 답한 것부터.")
    @GetMapping
    public ResponseEntity<PageResponse<AdminInquiryDto>> list(
            @RequestParam(defaultValue = "OPEN") InquiryStatus status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(inquiryService.list(status, page, size));
    }

    @Operation(summary = "답변 (다시 쓰면 덮어쓴다)", description = "고친 답변도 회원에게 «답변 도착» 으로 다시 보인다. 없는 문의 404(IQ002).")
    @PutMapping("/{id}/answer")
    public ResponseEntity<Void> answer(@PathVariable Long id, @Valid @RequestBody InquiryAnswerRequestDto request,
                                       @AuthenticationPrincipal CustomUserDetails admin) {
        inquiryService.answer(id, request.answer(), request.triage(), admin.getMember().getEmail());
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "원인·이슈 번호·해결 여부만 바꾸기", description = "답변은 그대로라 회원에게 «답변 도착» 이 다시 뜨지 않는다. 없는 문의 404(IQ002).")
    @PutMapping("/{id}/triage")
    public ResponseEntity<Void> triage(@PathVariable Long id, @Valid @RequestBody InquiryTriageDto request) {
        inquiryService.triage(id, request);
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "한 달 동안 온 문의의 원인별 수와 걸린 시간", description = "month 는 yyyy-MM. 없으면 이번 달.")
    @GetMapping("/causes")
    public ResponseEntity<InquiryCauseStatsDto> causes(@RequestParam(required = false) YearMonth month) {
        return ResponseEntity.ok(inquiryService.causes(month));
    }
}
