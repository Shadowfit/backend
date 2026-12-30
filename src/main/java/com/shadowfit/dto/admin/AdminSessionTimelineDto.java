package com.shadowfit.dto.admin;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.shadowfit.model.exercise.MeasurementStatus;
import com.shadowfit.model.exercise.Status;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.List;

/** 운동 한 건의 시간표(#1508). 관절 좌표·각도, 몸 정보, 칼로리는 싣지 않는다. */
public record AdminSessionTimelineDto(
        Long sessionId,
        String username,
        String exerciseName,
        Status status,
        @Schema(description = "왜 끝났나. 근거가 남아 있지 않으면 UNKNOWN — 추측하지 않는다") EndReason endReason,
        int totalReps,
        @Schema(nullable = true, description = "측정된 것이 없는 이유") MeasurementStatus measurementStatus,
        List<Event> events,
        @Schema(description = "이 시간표로는 알 수 없는 것") List<String> notRecorded
) {
    public enum EndReason { NOT_ENDED, USER, TIMEOUT, SERVER_ERROR, UNKNOWN }

    public record Event(
            @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd'T'HH:mm:ss") LocalDateTime at,
            String title,
            @Schema(nullable = true) String detail
    ) {
    }
}
