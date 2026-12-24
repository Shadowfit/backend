package com.shadowfit.dto.admin;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 관리자 회원 정지 본문(문서 40 R4).
 *
 * <p>Claude 선택(사용자 미확정): 설계의 {@code days: 7|30|null(영구)} 대신 이름 있는 값을 받는다 — {@code days} 를 빠뜨린
 * 요청이 가장 무거운 «영구 정지» 가 되는 것을 막으려고.
 */
public record AdminMemberSuspendRequestDto(
        @NotNull Period period,
        @Schema(description = "정지 사유(선택, 280자) — 조치 기록에 기간과 함께 남는다. 회원에게는 보이지 않는다")
        @Size(max = 280) String reason
) {
    @Getter
    @RequiredArgsConstructor
    public enum Period {
        DAYS_7("7일", 7),
        DAYS_30("30일", 30),
        PERMANENT("영구", null);

        private final String label;
        private final Integer days;
    }
}
