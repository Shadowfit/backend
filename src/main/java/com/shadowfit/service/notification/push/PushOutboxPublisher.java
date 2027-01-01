package com.shadowfit.service.notification.push;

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
 * 푸시 차선 발행기 — {@code PUSH_NOTIFICATION} 만 집는다(#1664).
 *
 * <p>기본 차선에 있을 때는 Expo 가 답하지 않으면 서킷이 열리기까지 5건 × 5초 동안 운동 종료 알림이 뒤에서 기다렸다.
 * 스케줄러 스레드는 6개라(SchedulerConfig) 이 차선과 주간 리포트·탈퇴 삭제가 함께 멈춰도 기본 차선이 쓸 스레드가 남는다.
 */
@Service
public class PushOutboxPublisher extends AbstractOutboxPublisher {

    public static final String LANE = "push";

    private final PushDispatchService pushDispatchService;

    public PushOutboxPublisher(@Qualifier("pushOutboxStore") OutboxEventStore store,
                               SessionMetrics sessionMetrics,
                               PushDispatchService pushDispatchService,
                               @Value("${outbox.push.max-retry:10}") int maxRetry,
                               @Value("${outbox.push.max-backoff-seconds:300}") long maxBackoffSeconds) {
        super(store, sessionMetrics, LANE, maxRetry, maxBackoffSeconds);
        this.pushDispatchService = pushDispatchService;
    }

    @Scheduled(fixedDelayString = "${outbox.push.poll-interval-ms:1000}",
               initialDelayString = "${outbox.push.initial-delay-ms:10000}")
    public void dispatchPending() {
        tick();
    }

    @Override
    protected DispatchOutcome dispatch(OutboxEvent event, boolean possiblyRedelivered) {
        // possiblyRedelivered 를 안 쓴다 — 이미 폰에 갔는지 알 길이 없어 구분해도 할 수 있는 게 없다
        // (social-cheer-and-group-feed.md §4-3 ⑨). aggregateId 는 notification id.
        return pushDispatchService.dispatch(event.getAggregateId());
    }
}
