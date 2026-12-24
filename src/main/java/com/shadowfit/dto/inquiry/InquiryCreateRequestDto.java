package com.shadowfit.dto.inquiry;

import com.shadowfit.model.inquiry.InquiryCategory;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** 문의 쓰기(문서 42). */
public record InquiryCreateRequestDto(
        @Schema(description = "ACCOUNT · WORKOUT · BUG · SUGGESTION · OTHER") @NotNull InquiryCategory category,
        @Schema(description = "문의 내용(1000자)") @NotBlank @Size(max = 1000) String content
) {
}
