package com.shadowfit.dto.recordquestion;

import io.swagger.v3.oas.annotations.media.Schema;

public record RecordAnswerDto(
        @Schema(description = "기록으로 답했으면 true, 답하지 않는 질문이면 false", requiredMode = Schema.RequiredMode.REQUIRED) boolean answered,
        @Schema(description = "답 또는 답하지 않는 이유", requiredMode = Schema.RequiredMode.REQUIRED) String answer) {
}
