package com.shadowfit.controller;

import com.shadowfit.dto.login.LoginRequestDto;
import com.shadowfit.dto.login.LoginResponseDto;
import com.shadowfit.dto.login.MemberRequestDto;
import com.shadowfit.dto.login.SignupResponseDto;
import com.shadowfit.dto.login.PasswordResetConfirmDto;
import com.shadowfit.dto.login.PasswordResetRequestDto;
import com.shadowfit.dto.login.ReissueRequestDto;
import com.shadowfit.dto.onboarding.OnboardingDto;
import com.shadowfit.dto.onboarding.OnboardingRequestDto;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.global.security.auth.CustomUserDetails;
import com.shadowfit.global.security.ratelimit.EmailKey;
import com.shadowfit.global.security.ratelimit.PasswordWorkGate;
import com.shadowfit.service.member.MemberService;
import com.shadowfit.service.member.OnboardingService;
import com.shadowfit.service.member.PasswordResetService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@Tag(name="인증/인가/온보딩", description="로그인/회원가입/회원정보수정")
@Slf4j
@RestController
@RequiredArgsConstructor
@RequestMapping("/member")
public class MemberController {
    private final MemberService memberService;
    private final OnboardingService onboardingService;
    private final PasswordResetService passwordResetService;
    private final PasswordWorkGate passwordWorkGate; // 비밀번호를 계산하는 세 요청이 지난다 (#1360)
    @Operation(summary="로그인",description = "로그인을 할 수 있음")
    @PostMapping("/login")
    public ResponseEntity<LoginResponseDto> getMemberProfile(
            @Valid @RequestBody LoginRequestDto request){
        LoginResponseDto response = passwordWorkGate.run(() -> memberService.login(request));
        return ResponseEntity.status(HttpStatus.OK).body(response);
    }

    @Operation(summary="토큰 재발급",
            description = "리프레시 토큰으로 액세스·리프레시 토큰을 재발급한다 (이슈 #135). "
                    + "액세스 토큰이 만료된 상태로 호출되는 것이 정상 경로라 인증을 요구하지 않는다 — "
                    + "신원은 리프레시 토큰 자신의 서명에서 나온다.")
    @PostMapping("/reissue")
    public ResponseEntity<LoginResponseDto> reissue(@Valid @RequestBody ReissueRequestDto dto){
        return ResponseEntity.ok(memberService.reissue(dto));
    }

    @Operation(summary="로그아웃",
            description = "요청자의 리프레시 토큰을 폐기한다. **요청 본문이 없다** — 지울 대상은 "
                    + "인증된 본인이고(decisions/token-lifecycle.md §1-1-ㄴ), 액세스 토큰은 "
                    + "블랙리스트를 두지 않으므로(#137 ㄴ-4) 남은 수명 동안 유효하다.")
    @PostMapping("/logout")
    public ResponseEntity<Void> Logout(@AuthenticationPrincipal CustomUserDetails userDetails){
        // 본문(accessToken·refreshToken)을 받던 것을 없앴다. 요청자 기준으로 바꾼 시점에
        // refreshToken 은 이미 안 쓰였고, accessToken 은 블랙리스트 등록에만 쓰이다가 #137 로
        // 그 자리마저 사라졌다 — 아무 데도 안 쓰는 값을 @NotBlank 로 요구하고 있던 셈이다.
        memberService.logout(userDetails.getMember().getEmail());
        return ResponseEntity.noContent().build();
    }

    @Operation(summary="회원가입",description = "회원가입을 할 수 있음")
    @PostMapping("/signup")
    public ResponseEntity<SignupResponseDto> signup(@Valid @RequestBody MemberRequestDto dto) {
        // 입력값(username)을 문자열 그대로 되돌리지 않는다 — JSON 으로 감싼다 (SignupResponseDto 주석, CodeQL java/xss).
        String username = passwordWorkGate.run(() -> memberService.signup(dto));
        return ResponseEntity.status(HttpStatus.OK).body(new SignupResponseDto(username));
    }

    @Operation(summary = "비밀번호 재설정 코드 요청",
            description = "가입한 이메일로 숫자 6자리 코드를 보낸다(문서 41). 가입하지 않은 이메일이어도 응답은 같다. "
                    + "같은 이메일은 60초에 한 번·하루 10번(429 A008), 서버에 메일 설정이 없으면 503 A011.")
    @PostMapping("/password/reset-request")
    public ResponseEntity<Void> requestPasswordReset(@Valid @RequestBody PasswordResetRequestDto dto) {
        passwordResetService.request(dto.email());
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "비밀번호 재설정",
            description = "메일로 받은 코드로 비밀번호를 바꾼다. 코드는 10분·5번까지. 바꾸면 모든 기기에서 로그아웃된다. "
                    + "코드가 틀렸거나 지났으면 400 A010.")
    @PostMapping("/password/reset")
    public ResponseEntity<Void> resetPassword(@Valid @RequestBody PasswordResetConfirmDto dto) {
        passwordWorkGate.run(() -> {
            passwordResetService.confirm(dto);
            return null;
        });
        return ResponseEntity.noContent().build();
    }

    @Operation(summary="회원탈퇴", description = "회원탈퇴를 할 수 있음 (본인만)")
    @DeleteMapping("/{email}")
    public ResponseEntity<Void> deleteMember(@PathVariable("email") String email,
                                              @AuthenticationPrincipal CustomUserDetails userDetails){
        memberService.deleteAccount(requireSelf(email, userDetails));
        return ResponseEntity.noContent().build();
    }

    @Operation(summary="회원정보조회", description = "온보딩정보를 열람 할 수 있음 (본인만)")
    @GetMapping("/onboarding/{email}")
    public ResponseEntity<OnboardingDto> getOnboarding(@PathVariable("email") String email,
                                                        @AuthenticationPrincipal CustomUserDetails userDetails){
        OnboardingDto response = onboardingService.readOnboarding(requireSelf(email, userDetails));
        return ResponseEntity.ok(response);
    }

    @Operation(summary="온보딩 단계별 저장", description = "온보딩을 수정할 수 있음 (본인만)")
    @PatchMapping("/onboarding/{email}")
    public ResponseEntity<OnboardingDto> updateOnboarding(@PathVariable("email") String email,
                                                          @Valid @RequestBody OnboardingRequestDto dto,
                                                          @AuthenticationPrincipal CustomUserDetails userDetails){
        OnboardingDto response = onboardingService.updateOnboarding(requireSelf(email, userDetails), dto);
        return ResponseEntity.ok(response);

    }

    // 경로의 email을 신뢰하지 않고 인증된 본인인지 확인 (IDOR 방지). 돌려주는 것은 경로 값이 아니라 가입된 주소다.
    // 앱은 로그인 칸에 친 값을 그대로 경로에 넣는데 로그인은 대소문자를 안 가린다 — 여기만 가리면 로그인은 되는데 온보딩·탈퇴가
    // 403 으로 막혔다(2026-12-25).
    private String requireSelf(String pathEmail, CustomUserDetails userDetails) {
        // 🔴 인증 주체가 없을 수 있다 (#810). whitelist(/member/login·/member/signup)는 HTTP 메서드를 가리지 않고 열려 있어,
        //    `DELETE /member/login` 이 `@DeleteMapping("/{email}")` 에 email="login" 으로 매칭돼 인증 없이 여기까지 온다.
        //    예전에는 여기서 NPE → 500 + ERROR 로그라, 인증 없이 외부에서 ERROR 로그를 만들 수 있었다.
        if (userDetails == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        String mine = userDetails.getMember().getEmail();
        if (!EmailKey.same(pathEmail, mine)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        return mine;
    }

}
