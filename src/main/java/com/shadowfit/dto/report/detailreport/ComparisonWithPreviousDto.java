package com.shadowfit.dto.report.detailreport;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class ComparisonWithPreviousDto {
    // 예: +5. 두 세션 중 하나라도 점수가 없으면(미측정, 횟수만 재는 종목) null — caloriesDiff 와 같은 이유.
    @Schema(nullable = true)
    private Integer syncRateDiff;
    private int workoutMinutesDiff;  // 예: -2
    // 예: +30. 두 세션 중 하나라도 칼로리가 null(체중을 몰라 못 잼, 2026-10-21 CalorieEstimator)이면 null —
    // 없는 값을 0 으로 치면 «지난번 대비 −56» 같은 가짜 차이가 나온다.
    @Schema(nullable = true)
    private Integer caloriesDiff;
}