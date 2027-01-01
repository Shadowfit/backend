package com.shadowfit.dto.social;

import com.shadowfit.model.member.SocialProvider;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@Schema(description = "소셜 로그인 req")
public record SocialLoginRequestDto(
        @NotNull SocialProvider provider,
        @Schema(description = "구글은 ID 토큰, 카카오는 액세스 토큰")
        @NotBlank @Size(max = 4096) String token) {
}
