package com.shadowfit.dto.report.record;

import com.shadowfit.model.report.Mood;
import jakarta.validation.constraints.Size;
import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class DailyLogRequestDto {

    // 날짜 정보를 "2026-03-31" 형식의 문자열로 안전하게 받기 위해 사용
    @NotNull(message = "날짜는 필수 입력 값입니다.")
    @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd", timezone = "Asia/Seoul")
    private LocalDate logDate;

    // 사용자가 입력한 짧은 운동 소감 또는 메모
    // 상한은 DB TEXT(65,535바이트)에 4바이트 글자로도 들어가는 최대 글자 수 — 넘으면 500 이었다(계약 시험이 찾음, 2026-12-24).
    // 화면의 500자 제한은 앱이 따로 둔다(frontend/utils/dailyLog.ts).
    @Size(max = 16383)
    private String memo;

    // 그날의 기분 상태 (GREAT, GOOD, NORMAL, BAD, TERRIBLE)
    private Mood mood;
}