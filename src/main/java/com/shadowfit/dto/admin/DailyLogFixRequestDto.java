package com.shadowfit.dto.admin;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.util.List;

/** 다시 셀 일지(회원 하루치). 미리 보기에서 확인한 것만 넣는다. */
public record DailyLogFixRequestDto(@NotEmpty @Size(max = 100) List<@NotNull @Valid DailyLogKey> days) {

    public record DailyLogKey(@NotNull Long memberId, @NotNull LocalDate logDate) {
    }
}
