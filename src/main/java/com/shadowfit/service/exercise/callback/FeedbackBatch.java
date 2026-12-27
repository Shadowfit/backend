package com.shadowfit.service.exercise.callback;

import lombok.Builder;
import lombok.Singular;

import java.time.Instant;
import java.util.List;

/** AI 가 보낸 음성 피드백 묶음 — gRPC {@code FeedbackBatchRequest} 를 입구에서 옮겨 담은 값. */
@Builder
public record FeedbackBatch(
        long sessionId,
        int setNo,
        boolean isFinal,
        @Singular List<Event> events
) {
    /**
     * @param occurredAt 판정 시각. {@code null} = 안 보냈거나 잘못된 값
     * @param repNumber  1부터. 0 = 안 보냄
     */
    @Builder
    public record Event(
            String feedbackType,
            double syncRateAtTrigger,
            Instant occurredAt,
            int repNumber
    ) {
        /** 문자열의 «안 보냄» 은 proto3 와 같이 빈 문자열이다. */
        public Event {
            feedbackType = feedbackType == null ? "" : feedbackType;
        }
    }
}
