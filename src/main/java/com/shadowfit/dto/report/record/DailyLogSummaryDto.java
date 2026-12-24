package com.shadowfit.dto.report.record;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class DailyLogSummaryDto {
    private String dayOfWeek;    // "월", "화", "수" ... (또는 "MON", "TUE")
    private int workoutMinutes;  // 해당 요일의 운동 시간 (그래프 높이 결정)
    // JSON 이름은 예전부터 today 다(Lombok 이 isToday() 를 만든다). 이름을 안 적으면 springdoc 3 이 isToday 를 하나 더 내보낸다.
    @JsonProperty("today")
    private boolean isToday;     // 오늘 날짜인지 여부 (디자인의 노란색 강조용)
}
