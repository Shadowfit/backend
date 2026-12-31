package com.shadowfit.dto.recordquestion;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RecordQuestionRequestDto(
        @NotBlank(message = "질문을 적어 주세요.") @Size(max = 200, message = "질문은 200자까지 적을 수 있어요.") String question) {
}
