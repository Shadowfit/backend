package com.shadowfit.service.member.social;

import com.shadowfit.global.observability.CorrelationIds;
import com.shadowfit.model.member.SocialProvider;
import com.shadowfit.model.outbox.DispatchOutcome;
import com.shadowfit.model.outbox.OutboxEvent;
import com.shadowfit.repository.member.SocialAccountRepository;
import com.shadowfit.repository.outbox.OutboxEventRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** 탈퇴 때의 카카오 연결 해제. 구글은 서버에 토큰을 두지 않아 부를 것이 없다. */
@Service
@RequiredArgsConstructor
public class KakaoUnlinkService {

    private final SocialAccountRepository socialAccountRepository;
    private final OutboxEventRepository outboxRepository;
    private final KakaoClient kakaoClient;
    private final ObjectMapper objectMapper;

    /** 회원 행을 지우기 <b>전에</b> 부른다 — 연결 정보는 회원과 함께 CASCADE 로 사라진다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(Long memberId) {
        socialAccountRepository.findAllByMemberId(memberId).stream()
                .filter(a -> a.getProvider() == SocialProvider.KAKAO)
                .forEach(a -> outboxRepository.save(
                        OutboxEvent.unlinkKakao(memberId, a.getProviderUserId(), CorrelationIds.current())));
    }

    public DispatchOutcome dispatch(OutboxEvent event) {
        String id;
        try {
            id = objectMapper.readTree(event.getPayload()).path("kakaoUserId").asString("");
        } catch (JacksonException e) {
            throw new IllegalArgumentException("연결 해제 이벤트를 읽을 수 없다 (id=" + event.getId() + ")", e);
        }
        if (id.isBlank()) {
            throw new IllegalArgumentException("연결 해제 대상이 없는 이벤트 (id=" + event.getId() + ")");
        }
        kakaoClient.unlink(id);
        return DispatchOutcome.SENT;
    }
}
