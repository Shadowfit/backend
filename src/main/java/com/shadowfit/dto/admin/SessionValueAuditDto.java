package com.shadowfit.dto.admin;

import com.fasterxml.jackson.annotation.JsonFormat;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDate;
import java.util.List;

/**
 * 완료된 세션 한 묶음을 대조한 결과(#1410).
 *
 * @param rawSince      이 날보다 먼저 시작한 세션은 좌표가 지워져 대조하지 못한다
 * @param scanned       이번 묶음에서 본 세션 수
 * @param uncheckable   그중 원본 회차가 없거나 줄어서 대조하지 못한 수
 * @param nextAfterId   다음 묶음의 {@code afterId}. {@code null} 이면 끝까지 봤다
 */
public record SessionValueAuditDto(@JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd") LocalDate rawSince,
                                   int scanned, int uncheckable, List<DerivedValueDiffDto> diffs,
                                   @Schema(nullable = true) Long nextAfterId) {
}
