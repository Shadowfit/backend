package com.shadowfit.dto.admin;

import com.fasterxml.jackson.annotation.JsonFormat;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Schema(description = "하루 한 번 도는 작업 하나와 최근 날짜별 결과 (#1453)")
public record AdminDailyJobDto(
        @Schema(description = "작업 이름") String jobName,
        @Schema(description = "화면에 보일 이름") String label,
        @Schema(description = "최근 날짜부터") List<JobDay> days
) {
    public enum JobDayStatus {
        SUCCESS, FAILED, RUNNING,
        /** 시작했지만 끝을 못 남겼다 — 도중에 죽었다 */ ABANDONED,
        /** 돌 시각이 지났는데 실행이 없다 */ MISSED,
        /** 아직 돌 시각이 아니다 */ WAITING,
        /** 기록을 남기기 전이다 */ UNKNOWN
    }

    @Schema(description = "하루 치 결과. 여러 번 돌았으면 성공이 있으면 성공, 없으면 마지막 실행")
    public record JobDay(
            @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd") LocalDate date,
            JobDayStatus status,
            @Schema(description = "그날 치로 돌린 횟수") int attempts,
            @Schema(description = "처리하거나 찾은 건수", nullable = true) Long affectedCount,
            @Schema(nullable = true) LocalDateTime startedAt,
            @Schema(nullable = true) LocalDateTime finishedAt,
            @Schema(description = "실패한 예외 종류", nullable = true) String error
    ) {}
}
