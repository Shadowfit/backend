package com.shadowfit.service.exercise;

import com.shadowfit.global.observability.CorrelationIds;
import com.shadowfit.model.exercise.Status;
import com.shadowfit.model.outbox.OutboxEvent;
import com.shadowfit.model.outbox.OutboxEventType;
import com.shadowfit.model.outbox.OutboxStatus;
import com.shadowfit.repository.exercise.SessionRepository;
import com.shadowfit.repository.outbox.OutboxEventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/** 장애가 난 워커의 세션을 재연결 대기열(아웃박스)에 넣는다. 트랜잭션이 프록시를 타도록 {@link SessionReattachService} 와 나눈다. */
@Service
@RequiredArgsConstructor
@Slf4j
public class ReattachQueue {

    private final SessionRepository sessionRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final AiWorkers aiWorkers;

    /**
     * 워커 {@code workerIndex} 의 서킷브레이커가 OPEN 으로 전이하는 순간 호출된다(#581).
     * 그 워커에 붙어 있던(= 기록된 배정이 가리키는 인덱스가 {@code workerIndex} 인, 기록이 없으면
     * {@code floorMod(sessionId, 워커 수)} 인 — {@link AiWorkers#routeKeyFor} 와 같은 규칙)
     * IN_PROGRESS 세션마다 {@code REATTACH_ANALYSIS} 아웃박스 행을 하나씩 남긴다 — 실제 gRPC 재부착 호출은 여기서 하지 않는다(서킷이 막 열린 시점이라 어차피 실패한다). 발행기가
     * 폴링하며 재시도·백오프를 처리하다가, 컨테이너가 재기동돼 서킷이 다시 닫히면 그때 성공한다.
     *
     * <p>IN_PROGRESS 전체의 id·배정을 한 쿼리로 읽고 자바에서 걸러낸다 — 세션마다 {@link AiWorkers#routeKeyFor} 를 부르면
     * 세션 수만큼 쿼리가 나가는데, 이 메서드는 서킷 전이 리스너라 그 비용을 실패를 기록한 요청 스레드가 진다.
     * 전체를 훑는 이유는 {@code findTimeoutCandidatesByStatus}
     * (스케줄러)와 같다 — 이 규모(DAU 1,000 가정 최대 116)에서 워커별 전용 쿼리를 새로 만들
     * 값어치가 없다.
     *
     * <p>서킷브레이커는 CLOSED↔OPEN↔HALF_OPEN 을 짧은 시간에 여러 번 오갈 수 있어(플래핑),
     * 같은 세션에 중복으로 큐잉하지 않도록 이미 PENDING/PROCESSING 인 행이 있으면 건너뛴다.
     */
    @Transactional
    public void enqueueForWorker(int workerIndex) {
        try (CorrelationIds.Scope task = CorrelationIds.startTask("ai-cb-open-w" + workerIndex)) {
            List<Long> targets = sessionRepository.findAiAssignmentsByStatus(Status.IN_PROGRESS).stream()
                    // 기록된 배정으로 «이 워커가 물고 있던» 세션을 가른다 — 해시를 다시 계산하면 N 이 바뀐 뒤에는
                    // 다른 워커의 세션을 재부착 대상으로 잘못 뽑는다. 기록 없는 옛 세션은 해시로 되돌아간다(routeKeyFor 와 같은 규칙).
                    .filter(a -> aiWorkers.workerFor(a.getId(), a.getAiInstanceEndpoint()) == workerIndex)
                    .map(SessionRepository.AiAssignment::getId)
                    .toList();

            int queued = 0;
            for (Long sessionId : targets) {
                if (outboxEventRepository.existsByAggregateIdAndEventTypeAndStatusIn(
                        sessionId, OutboxEventType.REATTACH_ANALYSIS,
                        List.of(OutboxStatus.PENDING, OutboxStatus.PROCESSING))) {
                    continue;
                }
                outboxEventRepository.save(OutboxEvent.reattachAnalysis(sessionId, CorrelationIds.current()));
                queued++;
            }
            if (queued > 0) {
                log.warn("AI 워커[{}] 서킷 OPEN — IN_PROGRESS {}건 중 {}건 재부착 큐잉(나머지는 이미 대기 중)",
                        workerIndex, targets.size(), queued);
            }
        }
    }
}
