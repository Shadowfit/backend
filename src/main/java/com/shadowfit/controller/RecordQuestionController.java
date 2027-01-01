package com.shadowfit.controller;

import com.shadowfit.dto.recordquestion.RecordAnswerDto;
import com.shadowfit.dto.recordquestion.RecordQuestionRequestDto;
import com.shadowfit.dto.recordquestion.RecordQuestionStatusDto;
import com.shadowfit.global.security.auth.CustomUserDetails;
import com.shadowfit.service.recordquestion.RecordQuestionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "내 기록에 묻기", description = "운동 기록에 대한 질문에 답한다(#1684). 기본은 꺼짐")
@RestController
@RequestMapping("/record-questions")
@RequiredArgsConstructor
public class RecordQuestionController {

    private final RecordQuestionService service;

    @Operation(summary = "켜져 있나")
    @GetMapping
    public ResponseEntity<RecordQuestionStatusDto> status() {
        return ResponseEntity.ok(new RecordQuestionStatusDto(service.isEnabled()));
    }

    @Operation(summary = "내 기록에 묻기",
            description = "본인 기록만 답한다. 통증·부상·진단 질문에는 답하지 않는다(200, answered=false). 하루 한도를 넘으면 429(RQ002), 꺼져 있거나 AI 가 답하지 못하면 503(RQ001)")
    @PostMapping
    public ResponseEntity<RecordAnswerDto> ask(@Valid @RequestBody RecordQuestionRequestDto request,
                                               @AuthenticationPrincipal CustomUserDetails userDetails) {
        return ResponseEntity.ok(service.ask(userDetails.getMember().getId(), request.question()));
    }
}
