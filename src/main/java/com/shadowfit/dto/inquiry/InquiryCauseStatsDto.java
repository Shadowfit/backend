package com.shadowfit.dto.inquiry;

import com.shadowfit.model.inquiry.InquiryCause;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 한 달 동안 온 문의의 원인별 수와 걸린 시간(#1472). */
public record InquiryCauseStatsDto(
        @Schema(example = "2026-12") String month,
        long total,
        @Schema(description = "많은 순") List<CauseRow> causes,
        @Schema(description = "문의가 이어진 GitHub 이슈. 많은 순") List<IssueRow> issues
) {
    public record CauseRow(
            @Schema(nullable = true, description = "null = 아직 안 고름") InquiryCause cause,
            long count,
            @Schema(description = "아직 해결되지 않은 수") long unresolved,
            @Schema(nullable = true, description = "첫 답변까지 걸린 분의 중앙값. 답한 것이 없으면 null") Long firstAnswerMinutes,
            @Schema(nullable = true, description = "해결까지 걸린 분의 중앙값. 해결된 것이 없으면 null") Long resolveMinutes
    ) {
    }

    public record IssueRow(int issueNumber, long count) {
    }
}
