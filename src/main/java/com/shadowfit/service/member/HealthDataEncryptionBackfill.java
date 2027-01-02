package com.shadowfit.service.member;

import com.shadowfit.global.security.crypto.HealthDataCipher;
import com.shadowfit.model.member.Member;
import com.shadowfit.repository.member.MemberRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Objects;

/**
 * 평문 열과 암호화 열을 맞춘다(docs/decisions/pii-column-encryption.md 1단계). 기동할 때마다 전부 본다 —
 * 비어 있는 것만 채우면, 이전 버전으로 되돌린 동안 평문만 바뀐 행이 옛 암호문을 들고 남는다.
 * 1단계에서는 평문이 원본이라 다르면 평문 쪽으로 덮는다. 3단계에서 평문 열과 함께 지운다.
 */
@Slf4j
@Service
public class HealthDataEncryptionBackfill {

    private static final int PAGE = 200;

    private final MemberRepository memberRepository;
    private final HealthDataCipher cipher;
    private final TransactionTemplate transaction;

    public HealthDataEncryptionBackfill(MemberRepository memberRepository, HealthDataCipher cipher,
                                        PlatformTransactionManager transactionManager) {
        this.memberRepository = memberRepository;
        this.cipher = cipher;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        try {
            run();
        } catch (RuntimeException e) {
            // 읽기는 아직 평문 열이라 앱은 떠야 한다. 다음 기동에서 다시 한다.
            log.error("키·몸무게 암호화 열 채우기 실패({})", e.getClass().getSimpleName());
        }
    }

    /** @return 고친 회원 수 */
    public int run() {
        int changed = 0;
        long after = 0;
        List<Long> ids;
        do {
            ids = memberRepository.findIdsWithHealthData(after, PageRequest.of(0, PAGE));
            for (Long id : ids) {
                // 한 사람씩 행을 잠그고 고친다 — 동시에 온 온보딩 저장·동의 철회를 덮지 않는다.
                if (Boolean.TRUE.equals(transaction.execute(status -> sync(id)))) changed++;
                after = id;
            }
        } while (ids.size() == PAGE);
        if (changed > 0) {
            log.info("키·몸무게 암호화 열을 맞춘 회원 {}명", changed);
        }
        return changed;
    }

    private boolean sync(Long id) {
        Member member = memberRepository.findByIdForUpdate(id).orElse(null);
        if (member == null
                || (matches(member.getHeight(), member.getHeightCiphertext())
                && matches(member.getWeight(), member.getWeightCiphertext()))) {
            return false;
        }
        member.storeHealthCiphertext(cipher.encrypt(member.getHeight()), cipher.encrypt(member.getWeight()));
        return true;
    }

    private boolean matches(Double plain, String ciphertext) {
        try {
            return Objects.equals(plain, cipher.decrypt(ciphertext));
        } catch (IllegalStateException e) {
            log.warn("복호화할 수 없는 암호문을 평문 열로 다시 만든다 — HEALTH_DATA_KEY 가 바뀌었는지 확인할 것");
            return false;
        }
    }
}
