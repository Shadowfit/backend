package com.shadowfit.service.audit;

import com.shadowfit.dto.admin.DerivedValueDiffDto.DerivedValueField;
import com.shadowfit.model.exercise.Session;
import com.shadowfit.model.exercise.SessionDelivery;
import com.shadowfit.model.exercise.SessionSet;
import com.shadowfit.model.exercise.SyncStats;
import com.shadowfit.repository.exercise.PoseDataRepository;
import com.shadowfit.repository.exercise.PoseDataRepository.RepSummaryProjection;
import com.shadowfit.repository.exercise.RejectedAttemptRepository;
import com.shadowfit.repository.exercise.SessionDeliveryRepository;
import com.shadowfit.repository.exercise.SessionSetRepository;
import com.shadowfit.service.exercise.ExerciseAnalysisCapabilities;
import com.shadowfit.service.exercise.SessionSetAssembler;
import com.shadowfit.service.exercise.SessionSyncStats;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 완료된 세션 하나의 저장값(싱크 통계·세트)을 {@code pose_data}·미인정 시도에서 다시 구해 비교한다 (#1410).
 * 식은 완료할 때와 같은 {@link SessionSyncStats}·{@link SessionSetAssembler} 를 쓴다. 읽기만 한다.
 */
@Component
@RequiredArgsConstructor
class SessionValueCheck {

    private final PoseDataRepository poseDataRepository;
    private final RejectedAttemptRepository rejectedAttemptRepository;
    private final SessionSetRepository sessionSetRepository;
    private final SessionDeliveryRepository sessionDeliveryRepository;

    /**
     * @param sync   다시 구한 통계. {@code null} = 이 세션은 통계를 비교하지 않는다
     * @param fields 다른 값. 비었으면 맞다
     */
    record Result(boolean checkable, SyncStats sync, List<SessionSet> sets, List<DerivedValueField> fields) {

        private static final Result UNCHECKABLE = new Result(false, null, List.of(), List.of());

        boolean differs() {
            return !fields.isEmpty();
        }

        boolean setsDiffer() {
            return fields.stream().anyMatch(f -> f.name().startsWith("set_"));
        }
    }

    Result check(Session session) {
        List<RepSummaryProjection> reps = poseDataRepository.findRepSummaries(session.getId(), session.getStartTime());
        if (rawIsMissing(session, reps.size())) {
            return Result.UNCHECKABLE;
        }
        List<DerivedValueField> fields = new ArrayList<>();

        SyncStats sync = null;
        // 횟수만 세는 종목은 완료할 때 통계를 비운다. 종목 설정을 나중에 바꿨으면 옛 점수는 당시 규칙의 값이므로 비교하지 않는다.
        if (!ExerciseAnalysisCapabilities.isCountOnly(session)) {
            sync = SessionSyncStats.resolve(session, reps,
                    rejectedAttemptRepository.findSummariesBySessionId(session.getId()), 0, 0, 0, 0);
            compare(fields, "avg_sync_rate", session.getAvgSyncRate(), sync.avg());
            compare(fields, "max_sync_rate", session.getMaxSyncRate(), sync.max());
            compare(fields, "min_sync_rate", session.getMinSyncRate(), sync.min());
        }

        List<SessionSet> sets = SessionSetAssembler.assemble(session, reps);
        compareSets(fields, sessionSetRepository.findBySessionIdOrderBySetNo(session.getId()), sets);
        return new Result(true, sync, sets, fields);
    }

    /** 완료할 때 있던 회차가 지금 모자라면 다시 구한 값이 오히려 틀리다 — 비교도 수정도 하지 않는다. */
    private boolean rawIsMissing(Session session, int repsNow) {
        int counted = session.getTotalReps() == null ? 0 : session.getTotalReps();
        if (repsNow == 0 && counted > 0) {
            return true; // 좌표가 지워졌거나, 회차 번호를 안 보내던 옛 AI 의 세션
        }
        if (session.isCompletedWithoutAi() && repsNow < counted) {
            return true; // 이 경로의 횟수는 저장된 회차 수였다
        }
        return sessionDeliveryRepository.findById(session.getId())
                .map(SessionDelivery::getRepsSaved)
                .filter(saved -> repsNow < saved)
                .isPresent();
    }

    private static void compare(List<DerivedValueField> out, String name, BigDecimal stored, BigDecimal now) {
        boolean same = stored == null || now == null ? stored == now : stored.compareTo(now) == 0;
        if (!same) {
            out.add(new DerivedValueField(name, text(stored), text(now)));
        }
    }

    private static void compareSets(List<DerivedValueField> out, List<SessionSet> stored, List<SessionSet> now) {
        Map<Integer, String> before = describe(stored);
        Map<Integer, String> after = describe(now);
        Map<Integer, String> all = new TreeMap<>(before);
        all.putAll(after);
        for (Integer no : all.keySet()) {
            if (!Objects.equals(before.get(no), after.get(no))) {
                out.add(new DerivedValueField("set_" + no, before.get(no), after.get(no)));
            }
        }
    }

    private static Map<Integer, String> describe(List<SessionSet> sets) {
        Function<SessionSet, String> line = s -> "%d회 평균 %s, %.2f~%.2f초".formatted(
                s.getReps(), s.getAvgSyncRate() == null ? "없음" : text(s.getAvgSyncRate()), s.getStartedSec(), s.getEndedSec());
        return sets.stream().collect(Collectors.toMap(SessionSet::getSetNo, line));
    }

    private static String text(BigDecimal value) {
        return value == null ? null : value.toPlainString();
    }
}
