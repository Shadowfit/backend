package com.shadowfit.service.exercise;

import com.google.protobuf.Timestamp;
import com.google.protobuf.util.Timestamps;
import com.shadowfit.grpc.AnalysisSource;
import com.shadowfit.grpc.FeedbackBatchRequest;
import com.shadowfit.grpc.FeedbackEvent;
import com.shadowfit.grpc.MeasurementStatus;
import com.shadowfit.grpc.PoseDataRequest;
import com.shadowfit.grpc.RejectedAttemptRequest;
import com.shadowfit.grpc.SessionCompleteRequest;
import com.shadowfit.service.exercise.callback.FeedbackBatch;
import com.shadowfit.service.exercise.callback.PoseFrame;
import com.shadowfit.service.exercise.callback.RejectedAttemptReport;
import com.shadowfit.service.exercise.callback.SessionCompletion;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 같은 타입의 값이 여럿이라 순서가 바뀌어도 컴파일된다 — 필드마다 다른 값을 넣어 뒤바뀜을 잡는다. */
@DisplayName("AiCallbackMapper — gRPC 값이 제자리로 옮겨지는가")
class AiCallbackMapperTest {

    @Test
    @DisplayName("세션 완료")
    void completion() {
        assertThat(AiCallbackMapper.toCompletion(SessionCompleteRequest.newBuilder()
                .setSessionId(1).setTotalReps(2).setAvgSyncRate(3).setMaxSyncRate(4).setMinSyncRate(5)
                .setMeasurementStatus(MeasurementStatus.MEASUREMENT_NO_REP)
                .setAnalysisSource(AnalysisSource.ANALYSIS_SOURCE_DEVICE)
                .setPoseModel("model").setJudgementRule("rule")
                .setDelivery(com.shadowfit.grpc.DeliveryCounts.newBuilder().setFramesReceived(6).setFramesJudged(7)
                        .setFramesWhole(true).setFirstRepNumber(8).addRepsNoAnswer(9)).build()))
                .isEqualTo(SessionCompletion.builder()
                        .sessionId(1).totalReps(2).avgSyncRate(3).maxSyncRate(4).minSyncRate(5)
                        .measurementStatus(com.shadowfit.model.exercise.MeasurementStatus.NO_REP)
                        .analysisSource(com.shadowfit.model.exercise.AnalysisSource.DEVICE)
                        .poseModel("model").judgementRule("rule")
                        .delivery(new com.shadowfit.model.exercise.SessionDelivery.AiDeliveryCounts(6, 7, true, 8, List.of(9)))
                        .build());
    }

    @Test
    @DisplayName("자세 프레임 — 순서도 그대로")
    void frames() {
        assertThat(AiCallbackMapper.toFrames(List.of(
                PoseDataRequest.newBuilder().setTimestampSec(1).setJointCoordinates("joints").setSyncRate(2)
                        .setFeedbackMessage("message").setRepNumber(3).setSmoothedKneeAngle(4).setLeadLeg("left")
                        .setTorsoTiltDeg(5).setStaggerRatio(6).build(),
                PoseDataRequest.getDefaultInstance())))
                .containsExactly(
                        PoseFrame.builder().timestampSec(1).jointCoordinates("joints").syncRate(2)
                                .feedbackMessage("message").repNumber(3).smoothedKneeAngle(4).leadLeg("left")
                                .torsoTiltDeg(5).staggerRatio(6).build(),
                        PoseFrame.builder().build());
    }

    @Test
    @DisplayName("피드백 묶음 — 안 보낸 시각은 1970 이 아니라 null")
    void feedback() {
        assertThat(AiCallbackMapper.toFeedbackBatch(FeedbackBatchRequest.newBuilder()
                .setSessionId(1).setSetNo(2).setIsFinal(true)
                .addEvents(FeedbackEvent.newBuilder().setFeedbackType("KNEE_OUT").setSyncRateAtTrigger(3)
                        .setOccurredAt(Timestamps.fromMillis(4_005)).setRepNumber(6))
                .addEvents(FeedbackEvent.newBuilder().setRepNumber(7)).build()))
                .isEqualTo(FeedbackBatch.builder()
                        .sessionId(1).setNo(2).isFinal(true)
                        .event(new FeedbackBatch.Event("KNEE_OUT", 3, Instant.ofEpochMilli(4_005), 6))
                        .event(new FeedbackBatch.Event("", 0, null, 7)).build());
    }

    @Test
    @DisplayName("피드백 묶음 — 잘못된 시각은 예외가 아니라 null (세션·횟수 검증이 먼저 답하게)")
    void feedbackWithInvalidTimestamp() {
        for (Timestamp invalid : List.of(Timestamp.newBuilder().setNanos(-1).build(),
                Timestamp.newBuilder().setSeconds(Long.MAX_VALUE).build())) {
            FeedbackBatch batch = AiCallbackMapper.toFeedbackBatch(FeedbackBatchRequest.newBuilder()
                    .addEvents(FeedbackEvent.newBuilder().setOccurredAt(invalid).setRepNumber(1)).build());
            assertThat(batch.events()).singleElement().extracting(FeedbackBatch.Event::occurredAt).isNull();
        }
    }

    @Test
    @DisplayName("미인정 시도")
    void rejectedAttempt() {
        assertThat(AiCallbackMapper.toRejectedAttempt(RejectedAttemptRequest.newBuilder()
                .setSessionId(1).setAttemptNumber(2).setReason("reason").setSyncRate(3).setMinKneeAngle(4)
                .setTorsoTiltDeg(5).setTimestampSec(6).setJointCoordinates("joints").build()))
                .isEqualTo(RejectedAttemptReport.builder()
                        .sessionId(1).attemptNumber(2).reason("reason").syncRate(3).minKneeAngle(4)
                        .torsoTiltDeg(5).timestampSec(6).jointCoordinates("joints").build());
    }
}
