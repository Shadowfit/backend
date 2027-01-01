package com.shadowfit.dto.social;

import com.shadowfit.dto.consent.ConsentItemDto;
import com.shadowfit.model.member.Sex;
import com.shadowfit.model.member.SocialProvider;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.util.List;

@Schema(description = "소셜 첫 가입 req — 이메일은 보내지 않는다(토큰에서 읽는다)")
public record SocialSignupRequestDto(
        @NotNull SocialProvider provider,
        @NotBlank @Size(max = 4096) String token,
        @NotBlank(message = "ID는 필수 입력 값입니다.")
        @Size(min = 3, max = 50, message = "ID는 3자 이상 50자 이하로 입력해주세요.") String username,
        Sex sex,
        @Schema(description = "만 14세 확인에만 쓰고 저장하지 않는다")
        @NotNull(message = "생년월일은 필수 입력 값입니다.") LocalDate birthDate,
        @Valid List<@NotNull(message = "동의 항목이 비어 있습니다.") ConsentItemDto> consents) {
}
