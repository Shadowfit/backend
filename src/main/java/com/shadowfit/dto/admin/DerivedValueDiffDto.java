package com.shadowfit.dto.admin;

import com.fasterxml.jackson.annotation.JsonFormat;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDate;
import java.util.List;

/**
 * 저장된 값이 원본에서 다시 구한 값과 다른 곳 하나(#1410). 세션이면 {@code sessionId}, 일지면 {@code logDate} 가 있다.
 */
public record DerivedValueDiffDto(Long memberId, @Schema(nullable = true) Long sessionId,
                                  @Schema(nullable = true) @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd") LocalDate logDate,
                                  List<DerivedValueField> fields) {

    /** @param stored 지금 저장된 값. {@code null} = 비어 있음. {@code recomputed} 는 다시 계산한 값 */
    public record DerivedValueField(String name, @Schema(nullable = true) String stored, @Schema(nullable = true) String recomputed) {
    }
}
