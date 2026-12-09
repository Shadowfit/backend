package com.shadowfit.dto.admin;

import com.shadowfit.model.outbox.OutboxEvent;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/** 실패한 아웃박스 한 건(문서 38 D2). 페이로드는 싣지 않는다 — 회원 탈퇴 정리 같은 이벤트는 개인 식별값을 담을 수 있다. */
@Schema(description = "실패한 아웃박스 이벤트")
public record AdminOutboxFailedDto(
        Long id,
        @Schema(description = "이벤트 종류", example = "STOP_ANALYSIS") String eventType,
        @Schema(description = "대상 종류", example = "SESSION") String aggregateType,
        @Schema(description = "대상 id(세션 id 등)") Long aggregateId,
        @Schema(description = "실패 전 재시도 횟수") Integer retryCount,
        @Schema(nullable = true, description = "마지막 실패 원인") String lastError,
        LocalDateTime createdAt,
        @Schema(description = "관리자가 다시 보낸 횟수") Integer requeueCount,
        @Schema(nullable = true)
        LocalDateTime lastRequeuedAt,
        @Schema(nullable = true, description = "마지막으로 다시 보낸 관리자") String lastRequeuedBy,
        @Schema(description = "이 화면에서 다시 보낼 수 있는가") boolean requeueable
) {
    public static AdminOutboxFailedDto of(OutboxEvent e, boolean requeueable) {
        return new AdminOutboxFailedDto(e.getId(), e.getEventType().name(), e.getAggregateType(), e.getAggregateId(),
                e.getRetryCount(), e.getLastError(), e.getCreatedAt(), e.getRequeueCount(),
                e.getLastRequeuedAt(), e.getLastRequeuedBy(), requeueable);
    }
}
