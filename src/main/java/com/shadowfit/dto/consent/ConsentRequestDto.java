package com.shadowfit.dto.consent;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "동의 기록 요청")
public class ConsentRequestDto {

    @NotEmpty(message = "동의 항목이 비어 있습니다.")
    @Valid
    @Schema(description = "동의한 항목들")
    private List<@NotNull(message = "동의 항목이 비어 있습니다.") ConsentItemDto> consents;   // 목록 안의 null 은 400 (전에는 500)
}
