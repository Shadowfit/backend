package com.shadowfit.dto.social;

import com.shadowfit.model.member.SocialProvider;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@Schema(description = "비밀번호 계정에 소셜 수단 연결 req")
public record SocialLinkRequestDto(
        @NotNull SocialProvider provider,
        @NotBlank @Size(max = 4096) String token,
        @NotBlank(message = "PASSWORD는 필수 입력 값입니다.") String password) {
}
