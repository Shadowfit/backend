package com.shadowfit.dto.admin;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 바꾼 뒤에 적는 이유(#1474). */
public record AdminChangeReasonDto(@NotBlank @Size(max = 300) String reason) {
}
