package com.shadowfit.service.member.social;

import com.shadowfit.dto.social.SocialLinkRequestDto;
import com.shadowfit.dto.social.SocialLoginRequestDto;
import com.shadowfit.dto.social.SocialLoginResponseDto;
import com.shadowfit.dto.social.SocialSignupRequestDto;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.model.member.SocialProvider;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 토큰 확인(바깥 HTTP)과 DB 작업을 나눈다 — 제공자가 느릴 때 DB 커넥션을 쥐고 기다리지 않게 여기에는 트랜잭션이 없다.
 */
@Service
public class SocialAuthService {

    private final List<SocialTokenVerifier> verifiers;
    private final SocialAccountService accounts;

    public SocialAuthService(List<SocialTokenVerifier> verifiers, SocialAccountService accounts) {
        this.verifiers = verifiers;
        this.accounts = accounts;
    }

    public SocialLoginResponseDto login(SocialLoginRequestDto dto) {
        return accounts.login(verify(dto.provider(), dto.token()));
    }

    public SocialLoginResponseDto signup(SocialSignupRequestDto dto) {
        return accounts.signup(verify(dto.provider(), dto.token()), dto);
    }

    public SocialLoginResponseDto link(SocialLinkRequestDto dto) {
        return accounts.link(verify(dto.provider(), dto.token()), dto.password());
    }

    private SocialIdentity verify(SocialProvider provider, String token) {
        return verifiers.stream().filter(v -> v.provider() == provider).findFirst()
                .orElseThrow(() -> new BusinessException(ErrorCode.SOCIAL_LOGIN_UNAVAILABLE))
                .verify(token);
    }
}
