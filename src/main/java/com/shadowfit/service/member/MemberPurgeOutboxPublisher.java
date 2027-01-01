package com.shadowfit.service.member;

import com.shadowfit.global.observability.SessionMetrics;
import com.shadowfit.model.outbox.DispatchOutcome;
import com.shadowfit.model.outbox.OutboxEvent;
import com.shadowfit.service.outbox.AbstractOutboxPublisher;
import com.shadowfit.service.outbox.OutboxEventStore;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * 탈퇴 삭제 차선 발행기 — {@code PURGE_MEMBER_DATA} 만 집는다.
 *
 * <p>이벤트 하나가 좌표 수만 행이나 사진 20여 장을 지운다. 기본 차선에 있을 때는 S3 가 느리거나 기록이 많은 회원이 탈퇴하면
 * 그동안 다른 회원의 종료 알림과 재부착이 뒤에서 기다렸다. 설정 숫자의 근거는 application.yml {@code outbox.member-purge.*} 주석.
 */
@Service
public class MemberPurgeOutboxPublisher extends AbstractOutboxPublisher {

    public static final String LANE = "member-purge";

    private final MemberPurgeService memberPurgeService;

    public MemberPurgeOutboxPublisher(@Qualifier("memberPurgeOutboxStore") OutboxEventStore store,
                                      SessionMetrics sessionMetrics,
                                      MemberPurgeService memberPurgeService,
                                      @Value("${outbox.member-purge.max-retry:10}") int maxRetry,
                                      @Value("${outbox.member-purge.max-backoff-seconds:300}") long maxBackoffSeconds) {
        super(store, sessionMetrics, LANE, maxRetry, maxBackoffSeconds);
        this.memberPurgeService = memberPurgeService;
    }

    @Scheduled(fixedDelayString = "${outbox.member-purge.poll-interval-ms:5000}",
               initialDelayString = "${outbox.member-purge.initial-delay-ms:15000}")
    public void dispatchPending() {
        tick();
    }

    @Override
    protected DispatchOutcome dispatch(OutboxEvent event, boolean possiblyRedelivered) {
        // possiblyRedelivered 를 안 쓴다 — 삭제는 멱등이라 회수분이든 아니든 결과가 같다. aggregateId 는 이미 지워진 회원 id 다.
        return memberPurgeService.dispatch(event);
    }
}
