package com.shadowfit.dto.inquiry;

import com.shadowfit.model.inquiry.InquiryCategory;
import com.shadowfit.model.inquiry.InquiryDiagnostics;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** 문의 쓰기(문서 42). */
public record InquiryCreateRequestDto(
        @Schema(description = "ACCOUNT · WORKOUT · BUG · SUGGESTION · OTHER") @NotNull InquiryCategory category,
        @Schema(description = "문의 내용(1000자)") @NotBlank @Size(max = 1000) String content,
        @Schema(nullable = true, description = "기기 정보(#1507). 회원이 뺐거나 옛 앱이면 없다") @Valid InquiryDiagnostics diagnostics
) {
}
