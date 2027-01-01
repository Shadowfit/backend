package com.shadowfit.service.member.social;

import com.shadowfit.dto.login.LoginRequestDto;
import com.shadowfit.dto.login.LoginResponseDto;
import com.shadowfit.dto.social.SocialLoginResponseDto;
import com.shadowfit.dto.social.SocialSignupRequestDto;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.global.security.ratelimit.EmailKey;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.SocialAccount;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.repository.member.SocialAccountRepository;
import com.shadowfit.service.member.MemberService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;

/** 확인된 신원을 회원과 잇는다. 규칙은 docs/decisions/oauth-implementation-considerations.md §9. */
@Service
@RequiredArgsConstructor
public class SocialAccountService {

    private final SocialAccountRepository socialAccountRepository;
    private final MemberRepository memberRepository;
    private final MemberService memberService;
    private final Clock clock;

    @Transactional
    public SocialLoginResponseDto login(SocialIdentity identity) {
        var linked = socialAccountRepository
                .findByProviderAndProviderUserId(identity.provider(), identity.providerUserId());
        if (linked.isPresent()) {
            // 제공자 쪽 이메일이 그 뒤에 바뀌었어도 계정은 «제공자 식별자» 로 찾는다.
            return issue(linked.get().getMember());
        }
        String email = requireVerifiedEmail(identity);
        return memberRepository.findByEmail(email)
                .filter(m -> EmailKey.same(email, m.getEmail()))
                // 이메일이 같다는 것만으로는 잇지 않는다 — 지금 가입은 이메일 소유를 확인하지 않아, 남이 먼저 만든 계정일 수 있다.
                .map(m -> SocialLoginResponseDto.linkRequired(m.getEmail(), m.getPassword() != null,
                        socialAccountRepository.findAllByMemberId(m.getId()).stream()
                                .map(SocialAccount::getProvider).toList()))
                .orElseGet(() -> SocialLoginResponseDto.signupRequired(email));
    }

    @Transactional
    public SocialLoginResponseDto signup(SocialIdentity identity, SocialSignupRequestDto dto) {
        rejectIfLinked(identity);
        String email = requireVerifiedEmail(identity);
        Member member = memberService.createSocialMember(email, dto.username(), dto.sex(), dto.birthDate(), dto.consents());
        connect(member, identity);
        return issue(member);
    }

    @Transactional
    public SocialLoginResponseDto link(SocialIdentity identity, String password) {
        rejectIfLinked(identity);
        String email = requireVerifiedEmail(identity);
        // 비밀번호 로그인과 같은 길 — 시도 제한·정지 검사·세션 발급이 그대로 적용된다.
        LoginResponseDto session = memberService.login(new LoginRequestDto(email, password));
        Member member = memberRepository.findByEmail(email)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        connect(member, identity);
        return SocialLoginResponseDto.loggedIn(member.getEmail(), session.getAccessToken(),
                session.getRefreshToken(), session.getRole());
    }

    private SocialLoginResponseDto issue(Member member) {
        LoginResponseDto session = memberService.issueSession(member);
        return SocialLoginResponseDto.loggedIn(member.getEmail(), session.getAccessToken(),
                session.getRefreshToken(), session.getRole());
    }

    private void rejectIfLinked(SocialIdentity identity) {
        if (socialAccountRepository
                .findByProviderAndProviderUserId(identity.provider(), identity.providerUserId()).isPresent()) {
            throw new BusinessException(ErrorCode.SOCIAL_ALREADY_LINKED);
        }
    }

    private void connect(Member member, SocialIdentity identity) {
        try {
            socialAccountRepository.saveAndFlush(new SocialAccount(member, identity.provider(),
                    identity.providerUserId(), LocalDateTime.now(clock)));
        } catch (DataIntegrityViolationException e) {
            // 같은 제공자의 다른 계정이 이미 연결돼 있거나, 동시에 두 번 눌렀다.
            throw new BusinessException(ErrorCode.SOCIAL_ALREADY_LINKED);
        }
    }

    private static String requireVerifiedEmail(SocialIdentity identity) {
        if (identity.email() == null || !identity.emailVerified() || identity.email().length() > 100) {
            throw new BusinessException(ErrorCode.SOCIAL_EMAIL_UNVERIFIED);
        }
        return identity.email();
    }
}
