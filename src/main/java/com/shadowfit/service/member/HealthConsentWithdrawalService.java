package com.shadowfit.service.member;

import com.shadowfit.dto.consent.ConsentStatusDto;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.model.member.ConsentType;
import com.shadowfit.model.member.HealthConsentWithdrawal;
import com.shadowfit.model.member.Member;
import com.shadowfit.repository.member.HealthConsentWithdrawalRepository;
import com.shadowfit.repository.member.MemberConsentRepository;
import com.shadowfit.repository.member.MemberRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

/**
 * 탈퇴하지 않고 건강정보 동의만 거두기(#1512, 2026-12-30 사용자 결정).
 *
 * <p>지우는 것: 키·몸무게·운동 수준, 그리고 몸무게로 계산해 저장한 칼로리(운동 시간을 알면 몸무게를 거꾸로 계산할 수 있다).
 * 남기는 것: 횟수·싱크로율·운동 시간 같은 운동 기록. 운동은 계속할 수 있고 칼로리는 계산하지 않는다({@code CalorieEstimator} 가 null).
 */
@Service
@RequiredArgsConstructor
public class HealthConsentWithdrawalService {

    private final MemberRepository memberRepository;
    private final MemberConsentRepository consentRepository;
    private final HealthConsentWithdrawalRepository withdrawalRepository;
    private final ConsentService consentService;
    private final Clock clock;

    // READ COMMITTED + 회원 행 락 — 온보딩 저장과 한 줄로 세운다. 이유는 MemberService.deleteAccount 와 같다.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ConsentStatusDto withdraw(Long memberId) {
        Member member = lock(memberId);
        // DATETIME 은 초 단위다. 이미 거둔 회원이 다시 불러도 처음 거둔 시각을 지킨다.
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        if (!withdrawalRepository.existsById(memberId)) {
            withdrawalRepository.save(new HealthConsentWithdrawal(memberId, now));
        }
        erase(member, now);
        return consentService.status(memberId);
    }

    /** 동의를 거둔 회원에게 남은 건강정보를 다시 지운다({@code HealthWithdrawalReplayService}). 그 사이 다시 동의했으면 두고 나온다. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void eraseLeftovers(Long memberId) {
        Member member = lock(memberId);
        withdrawalRepository.findById(memberId).ifPresent(w -> erase(member, w.getWithdrawnAt()));
    }

    private Member lock(Long memberId) {
        return memberRepository.findByIdForUpdate(memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
    }

    private void erase(Member member, LocalDateTime withdrawnAt) {
        consentRepository.findAllByMemberIdAndConsentTypeAndActiveTrue(member.getId(), ConsentType.HEALTH_INFO)
                .forEach(c -> c.withdraw(withdrawnAt));
        member.clearHealthInfo(withdrawnAt);
        withdrawalRepository.clearSessionCalories(member.getId());
        withdrawalRepository.clearDailyCalories(member.getId());
    }
}
