package com.shadowfit.dto.inquiry;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

import java.time.LocalDateTime;

/** 답변 읽음(문서 42). */
public record InquiryReadRequestDto(
        @Schema(description = "화면에 보인 답변 중 가장 늦은 answeredAt. 그 뒤에 달리거나 고쳐진 답변은 안 읽음으로 남는다")
        @NotNull LocalDateTime seenUntil
) {
}
