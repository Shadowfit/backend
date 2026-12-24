package com.shadowfit.dto.login;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Schema(description = "비밀번호 재설정 코드 요청")
public record PasswordResetRequestDto(
        // 형식은 가입(MemberRequestDto)과 같다.
        @Schema(description = "가입한 이메일", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "이메일은 필수 입력 값입니다.")
        @Email(regexp = "^\\S+@\\S+\\.\\S+$", message = "올바른 이메일 형식이 아닙니다.")
        @Size(max = 100, message = "이메일은 100자 이하로 입력해주세요.")
        String email) {
}
