package com.shadowfit.dto.recordquestion;

import io.swagger.v3.oas.annotations.media.Schema;

public record RecordQuestionStatusDto(
        @Schema(description = "false 면 앱이 입구를 숨긴다", requiredMode = Schema.RequiredMode.REQUIRED) boolean enabled) {
}
