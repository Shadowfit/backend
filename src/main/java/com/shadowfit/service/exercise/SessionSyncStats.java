package com.shadowfit.service.exercise;

import com.shadowfit.dto.report.RejectedAttemptProjection;
import com.shadowfit.model.exercise.Session;
import com.shadowfit.model.exercise.SyncStats;
import com.shadowfit.repository.exercise.PoseDataRepository.RepSummaryProjection;

import java.util.DoubleSummaryStatistics;
import java.util.List;
import java.util.Objects;

/** 세션 싱크 통계를 구하는 식. 완료 처리({@link SessionCompletionTx})와 저장값 대조({@code service.audit}, #1410)가 함께 쓴다. */
public final class SessionSyncStats {

    private SessionSyncStats() {
    }

    /**
     * [싱크 통계 집계] 세션의 avg/max/min sync 를 {@code pose_data} 에서 직접 계산한다 (이슈 #75).
     *
     * <p>집계는 여기, 대입은 {@link Session#complete} 안(상태 전이의 일부다).
     * 그 경계를 {@link SyncStats} 가 넘는다 — 셋을 묶어서 넘기므로 "avg 만 쓰고 max/min 은
     * 빠뜨리는" 아래 ②번 결함이 타입 수준에서 다시 일어날 수 없다.
     *
     * <p><b>왜 AI 가 보낸 값을 안 쓰는가</b> — 세 가지가 한꺼번에 틀려 있었다.
     * <ol>
     *   <li><b>재부착 세션은 후반 구간만 반영됐다.</b> AI 의 통계는 메모리의 {@code completed_reps}
     *       기준인데, 재부착하면 그게 비어서 시작한다. 재부착 이전 rep 의 sync_rate 는 AI 에 없고
     *       {@code pose_data} 에만 있다 — 그래서 <b>가진 쪽이 계산해야 한다.</b></li>
     *   <li><b>max/min 은 아예 저장되지 않았다.</b> AI 가 proto 로 보내는데 여기서 {@code set} 을
     *       안 해 컬럼이 항상 NULL 이었다.</li>
     *   <li><b>rep 이 있는데 통계가 비면 0.0 이 실제 값으로 저장됐다.</b> 아래 참고.</li>
     * </ol>
     *
     * <p><b>측정된 rep 이 없으면 0 이 아니라 {@code null} 이다.</b> 0 으로 두면 "측정 안 됨"이
     * "싱크로율 0%"로 둔갑해 월 평균을 끌어내린다 — 커밋 {@code 0914082} 가 고쳤던 바로 그 증상이고,
     * 그 방어({@code filter(Objects::nonNull)}, {@code SessionService.getCalendarMain} 의 월 평균)는
     * <b>null 만</b> 걸러내므로 저장된 0.0 은 못 막는다. 그래서 애초에 0 을 쓰지 않는다.
     *
     * <p>읽는 쪽 5곳 중 4곳은 이미 null 을 처리하고 있었고, {@code SessionReportResponseDto.of}
     * 하나만 {@code .intValue()} 로 바로 까서 NPE 가 났다 — 거기서 함께 막았다.
     *
     * <p>rep 가중 평균을 유지하는 이유는 {@code findRepSummaries} 주석 참고 — 다운샘플 때문에
     * 프레임 단위로 평균 내면 값이 달라진다.
     *
     * <p>🔵 <b>2026-10-21 — «평균 싱크로율 = 모든 시도».</b> 인정 반복(rep 하나에 값 하나)에 더해 «미인정 시도»(V35, 시도
     * 하나에 값 하나)를 같은 무게로 넣어 avg/max/min 을 낸다. 판정 기준을 엄격하게 둔 채 미달 시도를 빼고 평균을 내면
     * «좋은 자세만 세니 점수는 무조건 좋다» 가 되기 때문이다(docs/decisions/counted-reps-vs-scored-attempts.md, 사용자 결정).
     * {@code total_reps}·세트는 그대로 인정 반복만이다. 그래서 이 날짜 이후 세션의 {@code avg_sync_rate} 는 «센 반복의 평균» 이
     * 아니라 «시도의 평균» 이고, 그 전 세션과 비교하면(지난번 대비·주간 평균) 미인정 시도가 있던 만큼 낮게 나온다.
     * 미인정 시도가 없는 세션은 예전과 값이 같다.
     */
    public static SyncStats resolve(Session session, List<RepSummaryProjection> reps,
                                    List<RejectedAttemptProjection> rejectedAttempts,
                                    int aiTotalReps, double aiAvg, double aiMax, double aiMin) {
        // 횟수만 세는 종목은 sync_rate 자체가 없다 — AI 가 보낸 0.0 을 «싱크로율 0%» 로 저장하지 않도록 먼저 접는다.
        // (세트 표는 같은 rep 목록으로 따로 만들어지므로 여기서 통계를 비워도 세트 경계에는 영향이 없다.)
        if (ExerciseAnalysisCapabilities.isCountOnly(session)) {
            return SyncStats.none();
        }
        // sync_rate 가 전부 null 인 rep 은 AVG 가 null 로 온다 — findRepAverageSyncRates 의 IS NOT NULL 과 같은 기준으로 건너뛴다.
        List<Double> repAverages = reps.stream()
                .map(RepSummaryProjection::getAvgSyncRate)
                .filter(Objects::nonNull)
                .toList();

        if (repAverages.isEmpty() && aiTotalReps > 0 && aiAvg > 0) {
            // (1) AI 는 rep 을 셌는데 rep_number 가 안 남았다 = rep_number 를 안 보내는 구버전 AI.
            // proto3 기본값 0 으로 들어와 위 쿼리(repNumber > 0)에 안 걸린다. 배포 순서를 안 맞춰도
            // 깨지지 않게 하려던 설계인데(PoseDataService 주석), 여기서 null 로 덮으면 그 구간에
            // 통계가 통째로 사라진다. 우리가 더 잘 계산할 수 없으므로 AI 가 보낸 값을 쓴다.
            // (미인정 시도는 여기 섞지 않는다 — 그 RPC 는 rep_number 를 보내는 AI 보다 뒤에 생겨 둘이 같이 오지 않는다.)
            return SyncStats.of(aiAvg, aiMax, aiMin);
        }

        DoubleSummaryStatistics stats = repAverages.stream()
                .mapToDouble(Double::doubleValue)
                .summaryStatistics();
        for (RejectedAttemptProjection attempt : rejectedAttempts) {
            if (attempt.syncRate() != null) {
                stats.accept(attempt.syncRate());
            }
        }
        if (stats.getCount() == 0) {
            // (2) 측정된 rep·시도가 정말 없다(0회 세션 등). 이때 AI 는 0.0 을 보내는데 그걸 저장하면 안 된다.
            return SyncStats.none();
        }
        return SyncStats.from(stats);
    }
}
