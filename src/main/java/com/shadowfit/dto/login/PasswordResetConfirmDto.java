package com.shadowfit.dto.login;

import com.shadowfit.global.validation.MaxUtf8Bytes;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

@Schema(description = "메일로 받은 코드로 비밀번호 바꾸기")
public record PasswordResetConfirmDto(
        @Schema(description = "코드를 요청한 이메일", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "이메일은 필수 입력 값입니다.")
        @Size(max = 100, message = "이메일은 100자 이하로 입력해주세요.")
        String email,

        @Schema(description = "메일로 받은 숫자 6자리", example = "012345", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "코드를 입력해주세요.")
        @Pattern(regexp = "^[0-9]{6}$", message = "코드는 숫자 6자리입니다.")
        String code,

        // 조건은 가입(MemberRequestDto)과 같다.
        @Schema(description = "새 비밀번호", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "비밀번호는 필수 입력 값입니다.")
        @Size(min = 6, message = "비밀번호는 6자 이상 입력해주세요.")
        @MaxUtf8Bytes(value = 72, message = "비밀번호가 너무 깁니다. (영문·숫자 기준 72자, 한글은 24자 이내)")
        String newPassword) {
}
