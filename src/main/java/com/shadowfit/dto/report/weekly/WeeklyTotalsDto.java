package com.shadowfit.dto.report.weekly;

import java.math.BigDecimal;

/**
 * 한 기간의 «A층» 집계 — {@code exercise_sessions} 한 표만 읽어서 나오는 값들.
 *
 * <p><b>왜 «A층» 인가</b> — 이 앱의 운동 데이터는 네 층으로 쌓여 있다:
 * 세션 헤더({@code exercise_sessions}, 세션당 1행) → 회차별 값
 * ({@code reports.detailed_analysis} JSON) → 프레임({@code pose_data}) → 관절 좌표(JSON 안).
 * 아래로 갈수록 말할 수 있는 것이 늘지만 부피가 자릿수로 뛴다. 주간 요약의 절반은 <b>맨 위층만
 * 읽어도</b> 나오고, 그게 이 DTO 다. 설계: {@code docs/decisions/report-generation-llm.md} §13.
 *
 * <p>화면·AI 총평·기록 질문이 쓰는 «평균 싱크로율» 은 {@link #repWeightedSyncRate} 하나다(2026-08 부터 문장이 썼고, 2027-01-01 사용자가
 * 모든 화면의 식으로 정했다 — docs/53-metric-definitions.md). {@link #sessionWeightedSyncRate} 는 이미 나간 응답 필드라 남겨 둘 뿐 쓰는 화면이 없다.
 *
 * @param sessions               완료된 세션 수
 * @param totalReps              총 회차 수 (측정 안 된 회차 포함)
 * @param repWeightedSyncRate    평균 싱크로율 — 동작 하나(인정 횟수 + 인정하지 않은 시도)가 한 표. 점수가 있는 세션이 없으면 null
 * @param sessionWeightedSyncRate 세션 가중 평균. 완료 세션이 없으면 null
 * @param activeDays             운동한 날 수 (같은 날 두 번은 하루로 센다)
 */
public record WeeklyTotalsDto(
        long sessions,
        long totalReps,
        BigDecimal repWeightedSyncRate,
        BigDecimal sessionWeightedSyncRate,
        long activeDays
) {

    /** 기록이 하나도 없는 주. 문장 규칙이 «사실» 만 말하게 하는 분기점이다. */
    public static WeeklyTotalsDto empty() {
        return new WeeklyTotalsDto(0L, 0L, null, null, 0L);
    }

    public boolean isEmpty() {
        return sessions == 0;
    }
}
