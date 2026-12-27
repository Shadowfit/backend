package com.shadowfit.service.exercise;

import com.shadowfit.model.exercise.Exercise;
import com.shadowfit.model.exercise.Session;

import java.math.BigDecimal;

/**
 * AI 로 가는 종목 코드·세트 목표·판정 기준 — proto3 라 null 을 못 실어 «없음» 을 빈 문자열·0 으로 접은 꼴.
 * {@code AnalyzeRequest}(시작)와 {@code ReattachRequest}(재부착)가 같은 변환을 쓰게 한 곳으로 모은다.
 *
 * <p>판정 기준 한 쌍(V34)은 세션의 종목에서 읽는다. 0 은 proto 에서 «안 보냄» 이라 AI 가 기본값(80/60)을 쓴다 —
 * 컬럼이 NOT NULL 이라 실제로는 항상 값이 있다.
 */
public record SessionTargets(String exerciseCode, int targetRepsPerSet, int targetSets,
                             double syncGoodThreshold, double syncWarnThreshold) {
    public static SessionTargets of(Session session) {
        Exercise exercise = session.getExercise();
        return new SessionTargets(
                codeOrEmpty(exercise),
                session.getTargetRepsPerSet() == null ? 0 : session.getTargetRepsPerSet(),
                session.getTargetSets() == null ? 0 : session.getTargetSets(),
                thresholdOrZero(exercise.getSyncGoodThreshold()),
                thresholdOrZero(exercise.getSyncWarnThreshold()));
    }

    /** {@code exercises.code} 는 NULL 허용(분석기 없는 종목) — proto 로는 빈 문자열이 «없음» 이다. */
    static String codeOrEmpty(Exercise exercise) {
        return exercise.getCode() == null ? "" : exercise.getCode();
    }

    /** proto3 double 의 «없음» 은 0 이다 — AI 가 0 을 받으면 기본값(80/60)을 쓴다. */
    static double thresholdOrZero(BigDecimal value) {
        return value == null ? 0.0 : value.doubleValue();
    }
}
