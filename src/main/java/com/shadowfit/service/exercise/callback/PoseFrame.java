package com.shadowfit.service.exercise.callback;

import lombok.Builder;

/**
 * AI 가 보낸 자세 프레임 하나 — gRPC {@code PoseDataRequest} 를 입구에서 옮겨 담은 값. 각 값의 뜻은 {@code proto/exercise.proto} 에 있다.
 *
 * <p>숫자의 «안 보냄» 은 proto3 와 같이 0 이다({@code repNumber}·{@code smoothedKneeAngle} 의 0 은 «미상»).
 */
@Builder
public record PoseFrame(
        double timestampSec,
        String jointCoordinates,
        double syncRate,
        String feedbackMessage,
        int repNumber,
        double smoothedKneeAngle,
        String leadLeg,
        double torsoTiltDeg,
        double staggerRatio
) {
    /** 문자열의 «안 보냄» 은 proto3 와 같이 빈 문자열이다. */
    public PoseFrame {
        jointCoordinates = jointCoordinates == null ? "" : jointCoordinates;
        feedbackMessage = feedbackMessage == null ? "" : feedbackMessage;
        leadLeg = leadLeg == null ? "" : leadLeg;
    }
}
