package com.shadowfit.controller;

import com.shadowfit.dto.inquiry.InquiryCreateRequestDto;
import com.shadowfit.dto.inquiry.InquiryDto;
import com.shadowfit.dto.inquiry.InquiryReadRequestDto;
import com.shadowfit.dto.inquiry.UnreadAnswerCountDto;
import com.shadowfit.global.security.auth.CustomUserDetails;
import com.shadowfit.service.inquiry.InquiryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "문의", description = "1:1 문의(문서 42) — 본인과 관리자만 본다")
@RestController
@RequestMapping("/inquiries")
@RequiredArgsConstructor
public class InquiryController {

    private final InquiryService inquiryService;

    @Operation(summary = "문의하기", description = "답변을 기다리는 문의가 5건이거나 하루 10건을 넘으면 409(IQ001).")
    @PostMapping
    public ResponseEntity<InquiryDto> create(@Valid @RequestBody InquiryCreateRequestDto request,
                                             @AuthenticationPrincipal CustomUserDetails userDetails) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(inquiryService.create(userDetails.getMember().getId(), request));
    }

    @Operation(summary = "내 문의 목록", description = "최근 것부터 100건. 답변이 있으면 함께 온다.")
    @GetMapping
    public ResponseEntity<List<InquiryDto>> mine(@AuthenticationPrincipal CustomUserDetails userDetails) {
        return ResponseEntity.ok(inquiryService.mine(userDetails.getMember().getId()));
    }

    @Operation(summary = "안 읽은 답변 수")
    @GetMapping("/unread-count")
    public ResponseEntity<UnreadAnswerCountDto> unreadCount(@AuthenticationPrincipal CustomUserDetails userDetails) {
        return ResponseEntity.ok(new UnreadAnswerCountDto(inquiryService.unreadAnswers(userDetails.getMember().getId())));
    }

    @Operation(summary = "답변 읽음 (멱등)", description = "seenUntil 까지 달린 내 답변을 읽음으로 바꾼다.")
    @PostMapping("/read")
    public ResponseEntity<Void> read(@Valid @RequestBody InquiryReadRequestDto request,
                                     @AuthenticationPrincipal CustomUserDetails userDetails) {
        inquiryService.markRead(userDetails.getMember().getId(), request.seenUntil());
        return ResponseEntity.noContent().build();
    }
}
