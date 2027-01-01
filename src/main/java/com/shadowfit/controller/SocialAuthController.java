package com.shadowfit.controller;

import com.shadowfit.dto.social.SocialLinkRequestDto;
import com.shadowfit.dto.social.SocialLoginRequestDto;
import com.shadowfit.dto.social.SocialLoginResponseDto;
import com.shadowfit.dto.social.SocialSignupRequestDto;
import com.shadowfit.service.member.social.SocialAuthService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "인증/인가/온보딩")
@RestController
@RequiredArgsConstructor
@RequestMapping("/member/oauth")
public class SocialAuthController {

    private final SocialAuthService socialAuthService;

    @Operation(summary = "소셜 로그인",
            description = "연결된 계정이면 LOGGED_IN, 처음이면 SIGNUP_REQUIRED, 같은 이메일의 계정이 있으면 LINK_REQUIRED. "
                    + "토큰이 틀리면 401 A012, 확인된 이메일이 없으면 400 A013, 설정이 없거나 제공자에게 닿지 않으면 503 A014.")
    @PostMapping("/login")
    public ResponseEntity<SocialLoginResponseDto> login(@Valid @RequestBody SocialLoginRequestDto dto) {
        return ResponseEntity.ok(socialAuthService.login(dto));
    }

    @Operation(summary = "소셜 첫 가입", description = "가입하고 바로 로그인한다. 나이·약관·닉네임 규칙은 일반 가입과 같다.")
    @PostMapping("/signup")
    public ResponseEntity<SocialLoginResponseDto> signup(@Valid @RequestBody SocialSignupRequestDto dto) {
        return ResponseEntity.ok(socialAuthService.signup(dto));
    }

    @Operation(summary = "기존 계정에 소셜 연결",
            description = "비밀번호를 확인한 뒤 연결하고 로그인한다. 비밀번호가 틀리면 401 A005(일반 로그인과 같은 시도 제한).")
    @PostMapping("/link")
    public ResponseEntity<SocialLoginResponseDto> link(@Valid @RequestBody SocialLinkRequestDto dto) {
        return ResponseEntity.ok(socialAuthService.link(dto));
    }
}
