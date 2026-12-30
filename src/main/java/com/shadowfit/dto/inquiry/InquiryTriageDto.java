package com.shadowfit.dto.inquiry;

import com.shadowfit.model.inquiry.InquiryCause;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/** 문의의 원인과 처리 상태(#1472). 회원에게는 보내지 않는다. */
public record InquiryTriageDto(
        @Schema(description = "USAGE · BUG · REQUEST · ACCOUNT · UNKNOWN") @NotNull InquiryCause cause,
        @Schema(nullable = true, description = "이어진 GitHub 이슈 번호") @Min(1) @Max(9_999_999) Integer issueNumber,
        @Schema(description = "원인까지 해결됐는가. 버그는 답한 뒤에도 고쳐질 때까지 false 로 둔다") boolean resolved
) {
}
