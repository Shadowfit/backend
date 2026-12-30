package com.shadowfit.dto.appevent;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

@Schema(description = "앱이 모아 둔 이벤트 묶음")
public record AppEventBatchDto(
        @NotNull(message = "이벤트 목록이 필요합니다.")
        @Size(max = 50, message = "이벤트는 한 번에 50개까지 보낼 수 있습니다.")
        List<AppEventItemDto> events,

        @Min(value = 0, message = "버린 개수는 0 이상이어야 합니다.")
        @Max(value = 100000, message = "버린 개수가 너무 큽니다.")
        @Schema(description = "휴대폰에 자리가 없거나 7일이 지나 보내지 못하고 버린 개수. 생략하면 0")
        Integer dropped
) {}
