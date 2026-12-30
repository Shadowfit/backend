package com.shadowfit.service.exercise;

import com.google.protobuf.util.Timestamps;
import com.shadowfit.grpc.DeliveryCounts;
import com.shadowfit.grpc.FeedbackBatchRequest;
import com.shadowfit.grpc.FeedbackEvent;
import com.shadowfit.grpc.PoseDataRequest;
import com.shadowfit.grpc.RejectedAttemptRequest;
import com.shadowfit.grpc.SessionCompleteRequest;
import com.shadowfit.model.exercise.AnalysisSource;
import com.shadowfit.model.exercise.MeasurementStatus;
import com.shadowfit.model.exercise.SessionDelivery.AiDeliveryCounts;
import com.shadowfit.service.exercise.callback.FeedbackBatch;
import com.shadowfit.service.exercise.callback.PoseFrame;
import com.shadowfit.service.exercise.callback.RejectedAttemptReport;
import com.shadowfit.service.exercise.callback.SessionCompletion;

import java.time.Instant;
import java.util.List;

/**
 * [AI → Spring] gRPC 메시지를 우리 쪽 타입으로 옮긴다. {@link ExerciseGrpcService} 만 부른다 — proto 가 바뀌어도 고칠 곳이
 * 여기서 끝나고, 저장·완료 로직은 gRPC 를 모른다({@code ArchitectureTest} 가 지킨다).
 *
 * <p>값을 검증하지 않는다. 범위·형식 검증은 받는 서비스가 한다.
 */
final class AiCallbackMapper {

    private AiCallbackMapper() {
    }

    static SessionCompletion toCompletion(SessionCompleteRequest proto) {
        return new SessionCompletion(
                proto.getSessionId(),
                proto.getTotalReps(),
                proto.getAvgSyncRate(),
                proto.getMaxSyncRate(),
                proto.getMinSyncRate(),
                toMeasurementStatus(proto.getMeasurementStatus()),
                toAnalysisSource(proto.getAnalysisSource()),
                proto.getPoseModel(),
                proto.getJudgementRule(),
                proto.hasDelivery() ? toDeliveryCounts(proto.getDelivery()) : null);
    }

    /** 보내지 않은 옛 AI 의 완료는 여기 오지 않는다({@code hasDelivery}). */
    private static AiDeliveryCounts toDeliveryCounts(DeliveryCounts proto) {
        return new AiDeliveryCounts(proto.getFramesReceived(), proto.getFramesJudged(), proto.getFramesWhole(),
                proto.getFirstRepNumber(), proto.getRepsNoAnswerList());
    }

    static List<PoseFrame> toFrames(List<PoseDataRequest> protos) {
        return protos.stream().map(AiCallbackMapper::toFrame).toList();
    }

    private static PoseFrame toFrame(PoseDataRequest proto) {
        return new PoseFrame(
                proto.getTimestampSec(),
                proto.getJointCoordinates(),
                proto.getSyncRate(),
                proto.getFeedbackMessage(),
                proto.getRepNumber(),
                proto.getSmoothedKneeAngle(),
                proto.getLeadLeg(),
                proto.getTorsoTiltDeg(),
                proto.getStaggerRatio());
    }

    static FeedbackBatch toFeedbackBatch(FeedbackBatchRequest proto) {
        return new FeedbackBatch(
                proto.getSessionId(),
                proto.getSetNo(),
                proto.getIsFinal(),
                proto.getEventsList().stream().map(AiCallbackMapper::toFeedbackEvent).toList());
    }

    private static FeedbackBatch.Event toFeedbackEvent(FeedbackEvent proto) {
        return new FeedbackBatch.Event(
                proto.getFeedbackType(),
                proto.getSyncRateAtTrigger(),
                // 안 보낸 시각을 그대로 옮기면 1970-01-01 이 된다(#288)
                // 잘못된 시각도 안 보낸 것으로 넘긴다 — 여기서 예외가 나면 세션·횟수 검증보다 먼저 INTERNAL 로 끝난다.
                proto.hasOccurredAt() && Timestamps.isValid(proto.getOccurredAt())
                        ? Instant.ofEpochMilli(Timestamps.toMillis(proto.getOccurredAt())) : null,
                proto.getRepNumber());
    }

    static RejectedAttemptReport toRejectedAttempt(RejectedAttemptRequest proto) {
        return new RejectedAttemptReport(
                proto.getSessionId(),
                proto.getAttemptNumber(),
                proto.getReason(),
                proto.getSyncRate(),
                proto.getMinKneeAngle(),
                proto.getTorsoTiltDeg(),
                proto.getTimestampSec(),
                proto.getJointCoordinates());
    }

    /**
     * proto 값 → 저장할 값. «측정됨»(OK)·모르는 값(신버전 AI 가 새 사유를 보낸 경우 {@code UNRECOGNIZED})은 {@code null} 이다 —
     * 모르는 사유를 억지로 어느 칸에 넣지 않는다. 사용자에게는 «측정 안 됨» 의 일반 안내가 나가고, 구체 사유만 비어 있다.
     */
    private static MeasurementStatus toMeasurementStatus(com.shadowfit.grpc.MeasurementStatus proto) {
        return switch (proto) {
            case MEASUREMENT_NO_POSE -> MeasurementStatus.NO_POSE;
            case MEASUREMENT_NOT_FULLY_VISIBLE -> MeasurementStatus.NOT_FULLY_VISIBLE;
            case MEASUREMENT_NO_REP -> MeasurementStatus.NO_REP;
            case MEASUREMENT_OK, UNRECOGNIZED -> null;
        };
    }

    /** proto 값 → 저장할 값. 모름(UNSPECIFIED)·모르는 값(UNRECOGNIZED)은 {@code null} 이다 — 억지로 어느 쪽에 넣지 않는다. */
    private static AnalysisSource toAnalysisSource(com.shadowfit.grpc.AnalysisSource proto) {
        return switch (proto) {
            case ANALYSIS_SOURCE_SERVER -> AnalysisSource.SERVER;
            case ANALYSIS_SOURCE_DEVICE -> AnalysisSource.DEVICE;
            case ANALYSIS_SOURCE_UNSPECIFIED, UNRECOGNIZED -> null;
        };
    }
}
