package com.shadowfit.dto.admin;

import com.shadowfit.model.admin.AdminChange;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/** 판정 설정을 바꾼 기록 한 줄(#1474). */
public record AdminChangeDto(
        Long id,
        LocalDateTime changedAt,
        @Schema(nullable = true, description = "바꾼 관리자") String changedBy,
        Long exerciseId,
        @Schema(description = "무엇을 무엇으로 바꿨나") String summary,
        @Schema(nullable = true, description = "이유. null = 아직 안 적음") String reason
) {
    public static AdminChangeDto from(AdminChange c) {
        return new AdminChangeDto(c.getId(), c.getChangedAt(), c.getChangedBy(), c.getExerciseId(), c.getSummary(), c.getReason());
    }
}
