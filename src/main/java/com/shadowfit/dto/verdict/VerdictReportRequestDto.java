package com.shadowfit.dto.verdict;

import com.shadowfit.model.verdict.VerdictReason;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

/** 판정 오류 신고 — 어느 회차가 왜 틀렸나. AI 판정은 서버가 리포트에서 읽어 함께 저장한다. */
public record VerdictReportRequestDto(
        @Schema(description = "인정 회차면 true, 미인정 시도면 false") @NotNull Boolean counted,
        @Schema(description = "counted 면 repNumber, 아니면 attemptNumber") @NotNull Integer repNo,
        @Schema(description = "SHOULD_COUNT 는 미인정 시도에만, 나머지는 인정 회차에만") @NotNull VerdictReason reason
) {
}
