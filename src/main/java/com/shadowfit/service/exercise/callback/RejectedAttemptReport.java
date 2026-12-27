package com.shadowfit.service.exercise.callback;

import lombok.Builder;

/**
 * AI 가 보낸 미인정 시도 하나 — gRPC {@code RejectedAttemptRequest} 를 입구에서 옮겨 담은 값.
 *
 * <p>{@code reason} 은 검증 전 원문이다. 알 수 없는 값을 거절하는 일은 {@code RejectedAttemptService} 가 한다.
 */
@Builder(toBuilder = true)
public record RejectedAttemptReport(
        long sessionId,
        int attemptNumber,
        String reason,
        double syncRate,
        double minKneeAngle,
        double torsoTiltDeg,
        double timestampSec,
        String jointCoordinates
) {
    /** 문자열의 «안 보냄» 은 proto3 와 같이 빈 문자열이다. */
    public RejectedAttemptReport {
        reason = reason == null ? "" : reason;
        jointCoordinates = jointCoordinates == null ? "" : jointCoordinates;
    }
}
