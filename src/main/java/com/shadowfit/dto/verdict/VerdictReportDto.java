package com.shadowfit.dto.verdict;

import com.shadowfit.model.verdict.VerdictReason;
import com.shadowfit.model.verdict.VerdictReport;
import io.swagger.v3.oas.annotations.media.Schema;

/** 내가 보낸 판정 오류 신고. 관리자가 정한 정답은 싣지 않고 확인했는지만 알린다. */
public record VerdictReportDto(
        boolean counted,
        int repNo,
        VerdictReason reason,
        @Schema(description = "관리자가 확인했다 — 이유를 더 바꿀 수 없다") boolean reviewed
) {
    public static VerdictReportDto from(VerdictReport v) {
        return new VerdictReportDto(v.isRepCounted(), v.getRepNo(), v.getReason(), v.getTruth() != null);
    }
}
