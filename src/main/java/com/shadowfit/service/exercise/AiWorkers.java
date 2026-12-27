package com.shadowfit.service.exercise;

import com.shadowfit.grpc.ExerciseServiceGrpc;
import com.shadowfit.repository.exercise.SessionRepository;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.function.IntConsumer;

/**
 * AI 워커로 가는 길 — 세션이 어느 워커에 붙었는지, 그 워커의 서킷과 스텁은 무엇인지 답한다.
 * 채널의 생성·종료는 {@link AiChannelPool} 이 맡는다.
 */
@Component
@RequiredArgsConstructor
public class AiWorkers {

    private final AiChannelPool channelPool;
    private final CircuitBreakerRegistry circuitBreakerRegistry;
    private final SessionRepository sessionRepository;

    /**
     * 워커별 서킷을 미리 만들고, OPEN 으로 바뀌면 그 워커 번호로 {@code listener} 를 부른다.
     *
     * <p>미리 만드는 이유(#556) — 안 만들면 그 워커로 첫 호출이 갈 때까지 /actuator/health 의 circuitBreakers 에 안 잡혀,
     * "워커 하나가 계속 조용하다"를 관측으로 구분할 수 없다.
     */
    void onCircuitOpen(IntConsumer listener) {
        for (int i = 0; i < channelPool.size(); i++) {
            final int workerIndex = i;
            circuitBreakerRegistry.circuitBreaker("aiServer-" + i).getEventPublisher().onStateTransition(event -> {
                if (event.getStateTransition().getToState() == CircuitBreaker.State.OPEN) {
                    listener.accept(workerIndex);
                }
            });
        }
    }

    // 워커별로 서킷을 분리한다 (#556, docs/decisions/circuit-breaker-worker-aggregation.md).
    //
    // 예전엔 인스턴스 하나("aiServer")를 세 호출(추출·분석시작·중단)이 공유했다 — 그때는
    // "워커"가 없었으니 맞는 설계였다. 채널 풀(883f508)이 워커 3개를 들여오면서 전제가
    // 깨졌는데, 실측(JUnit, 위 문서 §2-1)으로 두 가지가 다 확인됐다:
    //   - 균등 트래픽에서 워커 1개가 hang이면 실패율이 33%로 임계값(50%) 아래라 서킷이
    //     "영원히" 안 열려 그 워커가 무방비로 방치된다
    //   - 트래픽이 한 워커로 쏠리면 반대로 그 워커의 실패가 서킷을 열어 정상 워커까지 막는다
    // 라우팅 키(session_id/exercise_id, asyncStub/blockingStub 과 같은 키)로 채널을
    // 고르는 것과 동일한 방식으로 서킷도 나눠, 워커 하나의 장애가 그 워커의 서킷에만 반영되게
    // 한다. 이름에 워커 수를 박지 않은 이유는 application.yml 의 resilience4j 설정을
    // "configs.default"로 둬서다 — AI_WORKER_COUNT 가 바뀌어도 설정을 안 늘려도 된다.
    int indexFor(long routingKey) {
        return channelPool.indexFor(routingKey);
    }

    CircuitBreaker circuitBreaker(long routingKey) {
        return circuitBreakerRegistry.circuitBreaker("aiServer-" + indexFor(routingKey));
    }

    /**
     * 이 세션이 붙은 AI 워커의 채널 인덱스 — <b>기록된 배정</b>을 읽는다(ai-sticky-routing.md §5-2 ㄴ).
     *
     * <p>돌려주는 값은 0 이상 풀 크기 미만이라 {@link #indexFor} 에 그대로 넣어도 {@code floorMod} 가
     * 값을 안 바꾼다 — 그래서 {@link #asyncStub}/{@link #blockingStub}/{@link #circuitBreaker} 에
     * 세션 id 대신 이 값을 «라우팅 키» 로 넘기면 된다. 종목 id 를 키로 쓰는 추출 경로는 그대로 해시다.
     *
     * <p>기록이 없으면(이 기능 이전 세션·단위 테스트) {@code sessionId} 해시와 같은 값이다. DB 읽기가 실패하면
     * 해시로 «대신» 가지 않고 예외를 그대로 던진다 — 틀린 워커로 보내면 AI 가 세션을 모른다고 반려해 세션이
     * FAILED 로 걷히는데, 호출자(아웃박스)는 예외를 재시도로 처리하므로 잠깐 기다리는 쪽이 안전하다.
     */
    long routeKeyFor(long sessionId) {
        String recorded = sessionRepository.findAiInstanceEndpointById(sessionId).orElse(null);
        return channelPool.workerFor(sessionId, recorded);
    }

    /** 이미 읽어 둔 배정으로 워커를 고른다 — {@link #routeKeyFor} 와 같은 규칙이고 DB 를 읽지 않는다. */
    int workerFor(long sessionId, String recordedEndpoint) {
        return channelPool.workerFor(sessionId, recordedEndpoint);
    }

    /** 이 워커를 호출할 수 있나. {@code tryAcquirePermission} 과 달리 HALF_OPEN 의 허가를 소비하지 않는다. */
    boolean isReachable(long routingKey) {
        CircuitBreaker.State state = circuitBreaker(routingKey).getState();
        return state != CircuitBreaker.State.OPEN && state != CircuitBreaker.State.FORCED_OPEN;
    }

    // 인증 헤더·cid·데드라인(5초)은 풀이 붙인다 — 데드라인이 있어야 AI 가 hang 해도 onError(DEADLINE_EXCEEDED)로
    // 귀결돼 서킷브레이커가 실패로 센다.
    ExerciseServiceGrpc.ExerciseServiceStub asyncStub(long routingKey) {
        return channelPool.asyncStub(routingKey);
    }

    ExerciseServiceGrpc.ExerciseServiceBlockingStub blockingStub(long routingKey) {
        return channelPool.blockingStub(routingKey);
    }
}
