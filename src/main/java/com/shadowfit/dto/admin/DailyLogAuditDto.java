package com.shadowfit.dto.admin;

import java.util.List;

/** 일지 합계를 대조한 결과(#1410). {@code more} 면 한 번에 보여 주는 수를 넘었다 — 고친 뒤 다시 보면 나머지가 나온다. */
public record DailyLogAuditDto(List<DerivedValueDiffDto> diffs, boolean more) {
}
