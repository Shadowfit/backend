package com.shadowfit.service.member;

import com.shadowfit.dto.consent.ConsentItemDto;
import com.shadowfit.dto.consent.ConsentStatusDto;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.model.member.ConsentType;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.MemberConsent;
import com.shadowfit.repository.member.HealthConsentWithdrawalRepository;
import com.shadowfit.repository.member.MemberConsentRepository;
import com.shadowfit.repository.member.MemberRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.time.Clock;

/**
 * 약관·개인정보·건강정보 동의의 기록과 판정 (V36, docs/tasks/39 §A-1).
 *
 * <p><b>강제는 설정 하나({@code consent.enforce})로 켠다 — 기본은 꺼짐이다.</b> 이 서비스와 API 가 먼저 들어가고,
 * 앱이 동의 화면을 갖춘 뒤에 켠다. 먼저 켜면 동의 필드를 모르는 현재 앱의 가입이 전부 거절되고, 온보딩에서 키·몸무게를
 * 보내는 요청도 막힌다. 꺼져 있어도 <b>기록은 한다</b> — 새 앱이 동의를 보내면 그대로 쌓인다.
 *
 * <p>문서 버전은 설정({@code consent.version.*})이다. 처리방침이 개정되면 코드가 아니라 설정의 버전을 올리고, 그러면
 * {@link #status}의 {@code missing} 에 다시 잡혀 앱이 재동의를 받는다.
 */
@Slf4j
@Service
@Transactional(readOnly = true)
public class ConsentService {

    private final MemberConsentRepository consentRepository;
    private final MemberRepository memberRepository;
    private final HealthConsentWithdrawalRepository healthWithdrawalRepository;
    private final boolean enforce;
    private final Map<ConsentType, String> currentVersions = new EnumMap<>(ConsentType.class);
    private final Clock clock; // 동의 시각의 기준 — ClockConfig 빈(#640)

    public ConsentService(MemberConsentRepository consentRepository,
                          MemberRepository memberRepository,
                          HealthConsentWithdrawalRepository healthWithdrawalRepository,
                          @Value("${consent.enforce:false}") boolean enforce,
                          @Value("${consent.version.terms:v1}") String termsVersion,
                          @Value("${consent.version.privacy:v1}") String privacyVersion,
                          @Value("${consent.version.health-info:v1}") String healthInfoVersion,
                          @Value("${consent.version.community:v1}") String communityVersion,
                          @Value("${consent.version.usage-analytics:v1}") String usageVersion,
                          Clock clock) {
        this.clock = clock;
        this.consentRepository = consentRepository;
        this.memberRepository = memberRepository;
        this.healthWithdrawalRepository = healthWithdrawalRepository;
        this.enforce = enforce;
        currentVersions.put(ConsentType.TERMS, termsVersion);
        currentVersions.put(ConsentType.PRIVACY, privacyVersion);
        currentVersions.put(ConsentType.HEALTH_INFO, healthInfoVersion);
        currentVersions.put(ConsentType.COMMUNITY, communityVersion);
        currentVersions.put(ConsentType.USAGE_ANALYTICS, usageVersion);
    }

    public boolean isEnforced() {
        return enforce;
    }

    /**
     * 가입 요청이 가입 필수 문서(이용약관·개인정보)의 <b>현재 버전</b>에 동의했는가. 강제가 꺼져 있으면 아무것도 하지 않는다.
     *
     * @throws BusinessException CONSENT_REQUIRED — 빠진 문서가 있을 때 / CONSENT_VERSION_MISMATCH — 옛 버전일 때
     */
    public void requireAtSignup(List<ConsentItemDto> items) {
        if (!enforce) {
            return;
        }
        validateVersions(items);
        for (ConsentType type : ConsentType.values()) {
            if (type.isRequiredAtSignup() && !contains(items, type)) {
                throw new BusinessException(ErrorCode.CONSENT_REQUIRED);
            }
        }
    }

    /**
     * 커뮤니티 이용 규칙 동의(문서 40 R6) 없이는 모임을 만들거나 들어가거나 글·응원을 남길 수 없다. 읽기와 나가기는 막지 않는다 —
     * 동의가 생기기 전에 가입한 모임에서 나갈 수 있어야 한다. 강제가 꺼져 있으면 통과.
     */
    public void requireCommunity(Long memberId) {
        if (!enforce) {
            return;
        }
        if (!consentRepository.existsByMemberIdAndConsentTypeAndVersionAndActiveTrue(
                memberId, ConsentType.COMMUNITY, currentVersions.get(ConsentType.COMMUNITY))) {
            throw new BusinessException(ErrorCode.CONSENT_COMMUNITY_REQUIRED);
        }
    }

    /**
     * 건강정보 동의를 거둔 회원의 건강정보는 받지 않는다(#1512). <b>{@code consent.enforce} 와 상관없이 막는다</b> — 거둔 것을 모르는 옛 앱이나
     * 켜 둔 화면이 다시 저장하지 못하게. 다시 동의하면({@link #record}) 풀린다.
     */
    public void requireHealthNotWithdrawn(Long memberId) {
        if (healthWithdrawalRepository.existsById(memberId)) {
            throw new BusinessException(ErrorCode.CONSENT_HEALTH_REQUIRED);
        }
    }

    /** 이용 기록을 모아도 되는가(#1452). {@code consent.enforce} 와 상관없이 현재 버전에 동의한 회원만 true. */
    public boolean hasUsageConsent(Long memberId) {
        return consentRepository.existsByMemberIdAndConsentTypeAndVersionAndActiveTrue(
                memberId, ConsentType.USAGE_ANALYTICS, currentVersions.get(ConsentType.USAGE_ANALYTICS));
    }

    public long countUsageConsents() {
        return consentRepository.countByConsentTypeAndVersionAndActiveTrue(
                ConsentType.USAGE_ANALYTICS, currentVersions.get(ConsentType.USAGE_ANALYTICS));
    }

    /** 건강정보 동의 없이는 몸 정보(키·몸무게)를 받지 않는다. 강제가 꺼져 있으면 통과. */
    public void requireHealthInfo(Long memberId) {
        if (!enforce) {
            return;
        }
        if (!consentRepository.existsByMemberIdAndConsentTypeAndVersionAndActiveTrue(
                memberId, ConsentType.HEALTH_INFO, currentVersions.get(ConsentType.HEALTH_INFO))) {
            throw new BusinessException(ErrorCode.CONSENT_HEALTH_REQUIRED);
        }
    }

    /**
     * 동의를 기록한다. 같은 (회원, 종류, 버전)은 한 번만 — 다시 보내도 행이 늘지 않는다(멱등).
     * 비어 있으면 아무것도 하지 않는다 — 강제가 꺼진 동안 동의를 모르는 앱의 가입이 여기로 온다.
     */
    @Transactional
    public void record(Member member, List<ConsentItemDto> items) {
        if (items == null || items.isEmpty()) {
            return;
        }
        validateVersions(items);
        LocalDateTime now = LocalDateTime.now(clock);
        for (ConsentItemDto item : items) {
            if (item.getType() == ConsentType.HEALTH_INFO) {
                healthWithdrawalRepository.findById(member.getId()).ifPresent(healthWithdrawalRepository::delete);
            }
            if (consentRepository.existsByMemberIdAndConsentTypeAndVersionAndActiveTrue(
                    member.getId(), item.getType(), item.getVersion())) {
                continue;
            }
            consentRepository.save(MemberConsent.builder()
                    .member(member).consentType(item.getType()).version(item.getVersion()).agreedAt(now).build());
        }
    }

    /** 로그인한 회원의 동의를 기록하고 현황을 돌려준다. */
    @Transactional
    public ConsentStatusDto record(Long memberId, List<ConsentItemDto> items) {
        Member member = memberRepository.findById(memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        record(member, items);
        return status(memberId);
    }

    public ConsentStatusDto status(Long memberId) {
        // 거둔 동의는 뺀다 — 앱은 agreed 에 있으면 «동의한 상태» 로 읽는다.
        List<MemberConsent> history = consentRepository.findAllByMemberIdOrderByAgreedAtAsc(memberId).stream()
                .filter(c -> c.getWithdrawnAt() == null).toList();
        List<ConsentStatusDto.Agreed> agreed = new ArrayList<>();
        for (MemberConsent c : history) {
            agreed.add(new ConsentStatusDto.Agreed(c.getConsentType(), c.getVersion(), c.getAgreedAt()));
        }
        List<ConsentType> missing = new ArrayList<>();
        for (ConsentType type : ConsentType.values()) {
            if (!type.isRequiredAtSignup()) {
                continue;
            }
            boolean ok = history.stream().anyMatch(c ->
                    c.getConsentType() == type && c.getVersion().equals(currentVersions.get(type)));
            if (!ok) {
                missing.add(type);
            }
        }
        return new ConsentStatusDto(enforce, new EnumMap<>(currentVersions), agreed, missing);
    }

    /** 보낸 항목이 전부 «현재 버전» 인가 — 개정된 문서에 옛 버전으로 동의했다는 기록을 만들지 않는다. */
    private void validateVersions(List<ConsentItemDto> items) {
        if (items == null) {
            return;
        }
        for (ConsentItemDto item : items) {
            String current = currentVersions.get(item.getType());
            if (!current.equals(item.getVersion())) {
                log.info("동의 버전 불일치 — type={}, 받은={}, 현재={}", item.getType(), item.getVersion(), current);
                throw new BusinessException(ErrorCode.CONSENT_VERSION_MISMATCH);
            }
        }
    }

    private static boolean contains(List<ConsentItemDto> items, ConsentType type) {
        return items != null && items.stream().anyMatch(i -> i.getType() == type);
    }
}
