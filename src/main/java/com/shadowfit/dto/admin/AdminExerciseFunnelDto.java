package com.shadowfit.dto.admin;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.shadowfit.model.appevent.AppFunnelStage;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDate;
import java.util.List;

@Schema(description = "운동 화면을 연 뒤 어디까지 갔나(선택 동의한 회원만)")
public record AdminExerciseFunnelDto(
        @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd") LocalDate from,
        @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd") LocalDate to,
        @Schema(description = "지금 이용 기록 수집에 동의한 회원 수") long agreedMembers,
        @Schema(description = "단계 순서대로. 한 번 연 것은 가장 멀리 간 단계 하나로만 센다") List<StageCount> stages
) {
    public record StageCount(AppFunnelStage stage, long attempts) {}
}
