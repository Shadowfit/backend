package com.shadowfit.dto.appevent;

import io.swagger.v3.oas.annotations.media.Schema;

/** 형식이 틀려도 묶음 전체를 거절하지 않으려고 여기에는 검증을 달지 않는다. 한 건씩 {@code AppEventService} 가 본다. */
@Schema(description = "앱 이벤트 한 건. 이름과 값은 api/app-events.json 에 있는 것만 저장한다")
public record AppEventItemDto(
        @Schema(description = "앱이 만든 무작위 번호(UUID). 다시 보내도 한 번만 저장한다") String eventId,
        @Schema(description = "운동 화면을 열 때마다 새로 만드는 번호(UUID)") String attemptId,
        @Schema(description = "이벤트 이름", example = "camera_permission_result") String name,
        @Schema(description = "정해진 낱말이나 번호", example = "denied") String value,
        @Schema(description = "위치 확인의 마지막 안내", example = "OUT_OF_FRAME") String detail,
        @Schema(description = "휴대폰 시각(UTC, ISO-8601)", example = "2026-12-30T01:23:45Z") String occurredAt,
        @Schema(description = "앱 버전", example = "1.0.0") String appVersion
) {}
