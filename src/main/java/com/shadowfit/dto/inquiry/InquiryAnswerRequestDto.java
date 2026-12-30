package com.shadowfit.dto.inquiry;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 관리자 답변(문서 42). */
public record InquiryAnswerRequestDto(
        @Schema(description = "답변(1000자). 이미 답했으면 덮어쓴다") @NotBlank @Size(max = 1000) String answer,
        @Schema(nullable = true, description = "원인과 처리 상태. 없으면 지금 값을 그대로 둔다") @Valid InquiryTriageDto triage
) {
}
