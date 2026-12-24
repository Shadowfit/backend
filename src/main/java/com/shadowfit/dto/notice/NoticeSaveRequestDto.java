package com.shadowfit.dto.notice;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** 공지 쓰기·고치기(문서 43). */
public record NoticeSaveRequestDto(
        @NotBlank @Size(max = 100) String title,
        @NotBlank @Size(max = 2000) String content,
        @Schema(description = "목록 맨 위에 둔다") @NotNull Boolean pinned,
        @Schema(description = "true 면 회원에게 보인다. false 면 초안으로 두거나 내린다") @NotNull Boolean published
) {
}
