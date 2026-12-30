package com.shadowfit.service.member;

import com.shadowfit.dto.consent.ConsentStatusDto;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.model.member.ConsentType;
import com.shadowfit.repository.appevent.AppEventRepository;
import com.shadowfit.repository.member.MemberConsentRepository;
import com.shadowfit.repository.member.MemberRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

/** 이용 기록 수집 동의 거두기(#1452). 모아 둔 원본을 그 자리에서 지운다. 회원 번호가 없는 하루 개수는 남는다. */
@Service
@RequiredArgsConstructor
public class UsageConsentWithdrawalService {

    private final MemberRepository memberRepository;
    private final MemberConsentRepository consentRepository;
    private final AppEventRepository eventRepository;
    private final ConsentService consentService;
    private final Clock clock;

    // 이벤트 저장(AppEventService.receive)과 같은 회원 행을 잠근다 — 지운 직후에 다시 쌓이지 않는다.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ConsentStatusDto withdraw(Long memberId) {
        memberRepository.findByIdForUpdate(memberId).orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        consentRepository.findAllByMemberIdAndConsentTypeAndActiveTrue(memberId, ConsentType.USAGE_ANALYTICS)
                .forEach(c -> c.withdraw(now));
        eventRepository.deleteAllByMemberId(memberId);
        return consentService.status(memberId);
    }
}
