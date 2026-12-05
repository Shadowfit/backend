package com.shadowfit.dto.moderation;

import com.shadowfit.model.moderation.ReportReason;
import com.shadowfit.model.moderation.ReportTargetType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** 신고 요청(문서 40 R1). */
public record ReportRequestDto(
        @Schema(description = "FEED_POST(피드 글 id) · CHEER(응원 id) · MEMBER(회원 id)") @NotNull ReportTargetType targetType,
        @Schema(description = "대상 id") @NotNull Long targetId,
        @Schema(description = "SPAM · ABUSE · SEXUAL · HATE · PRIVACY · OTHER") @NotNull ReportReason reason,
        @Schema(description = "자세한 내용(선택, 300자)") @Size(max = 300) String detail
) {
}
