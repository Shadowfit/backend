package com.shadowfit.dto.admin;

import com.fasterxml.jackson.annotation.JsonFormat;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDate;

@Schema(description = "관리자 대시보드 — 한 주(월~일)에 가입한 회원이 어디까지 왔나")
public record AdminActivationWeekDto(
        @Schema(description = "그 주 월요일") @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd") LocalDate weekStart,
        @Schema(description = "그 주에 가입한 회원. 관리자와 트레이너, 탈퇴한 회원은 빠진다") long joinedCount,
        @Schema(description = "그중 운동을 한 번이라도 시작한 회원") long startedCount,
        @Schema(description = "그중 운동을 한 번이라도 끝까지 마친 회원(측정된 것이 있는 완료)") long completedCount,
        @Schema(description = "그중 첫 완료 뒤 7일이 다 지나 재방문을 판단할 수 있는 회원") long returnDueCount,
        @Schema(description = "returnDueCount 중 첫 완료 다음 날부터 7일 안에 다시 운동을 시작한 회원") long returnedCount
) {}
