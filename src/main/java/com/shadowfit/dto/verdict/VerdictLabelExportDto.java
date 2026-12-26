package com.shadowfit.dto.verdict;

import io.swagger.v3.oas.annotations.media.Schema;

/** {@code ai-server/scripts/accuracy_report.py} 에 넣는 두 파일의 내용. 한 번에 받아야 둘의 줄이 맞는다. */
public record VerdictLabelExportDto(
        @Schema(description = "들어간 회차 수") int count,
        @Schema(description = "labels.csv 내용 — 사람이 확인한 정답") String labels,
        @Schema(description = "results.csv 내용 — 신고할 때의 AI 판정") String results
) {
}
