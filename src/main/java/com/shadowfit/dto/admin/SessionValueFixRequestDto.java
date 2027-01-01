package com.shadowfit.dto.admin;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/** 다시 계산할 세션. 미리 보기에서 확인한 것만 넣는다. */
public record SessionValueFixRequestDto(@NotEmpty @Size(max = 100) List<@NotNull Long> sessionIds) {
}
