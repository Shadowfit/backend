package com.shadowfit.dto.moderation;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;

/** 관리자 조치의 사유(선택) — 감사 로그에 남는다. */
public record ModerationRequestDto(
        @Schema(description = "조치 사유(선택, 300자)") @Size(max = 300) String reason
) {
}
