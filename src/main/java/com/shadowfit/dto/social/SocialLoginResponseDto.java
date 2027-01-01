package com.shadowfit.dto.social;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.shadowfit.model.member.SocialProvider;
import com.shadowfit.model.member.UserRole;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

@Schema(description = "소셜 로그인 res")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SocialLoginResponseDto(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Status status,
        @Schema(description = "계정 이메일. 앱이 /member/onboarding/{email} 같은 경로에 쓴다",
                requiredMode = Schema.RequiredMode.REQUIRED) String email,
        @Schema(description = "LOGGED_IN 일 때만") String accessToken,
        @Schema(description = "LOGGED_IN 일 때만") String refreshToken,
        @Schema(description = "LOGGED_IN 일 때만") UserRole role,
        @Schema(description = "LINK_REQUIRED 일 때만 — false 면 비밀번호가 없어 linkedProviders 로 로그인해야 한다") Boolean hasPassword,
        @Schema(description = "LINK_REQUIRED 일 때만 — 이미 연결된 수단") List<SocialProvider> linkedProviders) {

    public enum Status { LOGGED_IN, SIGNUP_REQUIRED, LINK_REQUIRED }

    public static SocialLoginResponseDto loggedIn(String email, String accessToken, String refreshToken, UserRole role) {
        return new SocialLoginResponseDto(Status.LOGGED_IN, email, accessToken, refreshToken, role, null, null);
    }

    public static SocialLoginResponseDto signupRequired(String email) {
        return new SocialLoginResponseDto(Status.SIGNUP_REQUIRED, email, null, null, null, null, null);
    }

    public static SocialLoginResponseDto linkRequired(String email, boolean hasPassword, List<SocialProvider> linked) {
        return new SocialLoginResponseDto(Status.LINK_REQUIRED, email, null, null, null, hasPassword, linked);
    }
}
