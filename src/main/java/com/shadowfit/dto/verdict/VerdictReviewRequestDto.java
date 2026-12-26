package com.shadowfit.dto.verdict;

import com.shadowfit.model.verdict.VerdictTruth;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

/** 관리자가 확인한 정답. */
public record VerdictReviewRequestDto(
        @Schema(description = "GOOD · BAD · NOT_A_REP · UNKNOWN(알 수 없음, 라벨에서 뺀다)") @NotNull VerdictTruth truth
) {
}
