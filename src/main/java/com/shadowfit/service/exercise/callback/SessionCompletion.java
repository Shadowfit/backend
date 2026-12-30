package com.shadowfit.service.exercise.callback;

import com.shadowfit.model.exercise.AnalysisSource;
import com.shadowfit.model.exercise.MeasurementStatus;
import com.shadowfit.model.exercise.SessionDelivery.AiDeliveryCounts;
import lombok.Builder;

/**
 * AI 가 보고한 세션 완료 — gRPC {@code SessionCompleteRequest} 를 입구에서 옮겨 담은 값.
 *
 * <p>{@code calories_burned}·{@code difficulty_level} 은 옮기지 않는다 — 쓰는 곳이 없다(칼로리는 {@code CalorieEstimator} 가 추정한다).
 *
 * @param measurementStatus 측정이 안 된 이유. {@code null} = 측정됨 또는 모름
 * @param analysisSource    프레임 입력 방식. {@code null} = 모름
 * @param delivery          단계별 숫자(#1454). {@code null} = 모름
 */
@Builder
public record SessionCompletion(
        long sessionId,
        int totalReps,
        double avgSyncRate,
        double maxSyncRate,
        double minSyncRate,
        MeasurementStatus measurementStatus,
        AnalysisSource analysisSource,
        String poseModel,
        String judgementRule,
        AiDeliveryCounts delivery
) {
    /** 문자열의 «안 보냄» 은 proto3 와 같이 빈 문자열이다. */
    public SessionCompletion {
        poseModel = poseModel == null ? "" : poseModel;
        judgementRule = judgementRule == null ? "" : judgementRule;
    }
}
