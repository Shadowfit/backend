package com.shadowfit.service.exercise;

import com.shadowfit.global.observability.CorrelationIds;
import com.shadowfit.global.observability.SessionMetrics;
import com.shadowfit.grpc.StopRequest;
import com.shadowfit.grpc.StopResponse;
import com.shadowfit.model.exercise.Status;
import com.shadowfit.model.outbox.DispatchOutcome;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.grpc.StatusRuntimeException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.concurrent.TimeUnit;

/** 끝난 세션의 분석을 멈추라고 AI 에 알리고, AI 가 세션을 잃었으면 저장된 회차로 마무리한다. */
@Service
@RequiredArgsConstructor
@Slf4j
public class AnalysisStopService {

    private final SessionService sessionService;
    private final SessionCompletionTx sessionCompletionTx;
    private final SessionMetrics sessionMetrics;
    private final AiWorkers aiWorkers;
    private final Clock clock; // «지금» 의 기준 — ClockConfig 빈(#640)

    /**
     * [STEP 4: AI 분석 중단 신호 송신] — 아웃박스 발행기가 호출하는 <b>동기</b> 송신.
     *
     * <p>[왜 동기인가] 이전에는 {@code endSession} 의 afterCommit 에서 fire-and-forget 으로 불렀고,
     * 호출자가 <b>사용자 요청 스레드</b>였으므로 비동기가 맞았다(응답을 AI 만큼 기다릴 수 없다).
     * 아웃박스가 들어오면서 호출자가 {@code @Scheduled} 발행기 스레드로 바뀌었고, 발행기는 결과를
     * 알아야 행 상태를 정한다(SENT / 재시도 / 터미널). fire-and-forget 으로는 아무것도 못 받는다.
     * 발행기 스레드는 대기해도 뺏길 일이 없어 블로킹 비용이 사실상 0이고, 순차 처리가 재시도·상태전이를
     * 한 곳에 모아준다. (docs/decisions/outbox-reliable-messaging.md §4-2-1)
     *
     * <p>처리량 상한은 "1 / AI 응답시간"이다. 부족해지면 논블로킹 재설계가 아니라 <b>발행기 다중화</b>가
     * 먼저다 — {@code SKIP LOCKED} 가 이미 행 단위 분배를 지원한다.
     *
     * @param possiblyRedelivered 이 행이 <b>이미 한 번 나갔을 수 있는</b> 회수분인가 (이슈 #152).
     *        아웃박스는 at-least-once 라 발행기가 송신 직후·결과 기록 전에 죽으면 lease 만료 후
     *        같은 {@code StopAnalysis} 가 다시 나간다. AI 수신부는 멱등하지 않아서(첫 호출이 세션
     *        상태를 제거한다) <b>두 번째 호출은 반드시 {@code success=false}</b> 로 답한다. 그 값이
     *        "AI 가 세션을 잃었다"가 아니라 "첫 호출이 이미 정상 처리했다"는 뜻일 수 있으므로,
     *        회수분에서는 세션을 FAILED 로 걷어내지 않는다. 아래 분기 참고.
     * @return 발행기가 행 상태로 옮길 결과 3분류. 예외를 던지지 않는다 — 모든 실패가 분류돼 나온다.
     */
    public DispatchOutcome stop(Long sessionId, boolean possiblyRedelivered) {
        try (CorrelationIds.Scope ignored = CorrelationIds.withSession(sessionId)) {
            log.info("AI 서버 분석 중단 요청 전송 - sessionId: {}", sessionId);

            StopRequest request = StopRequest.newBuilder().setSessionId(sessionId).build();

            long route = aiWorkers.routeKeyFor(sessionId);
            CircuitBreaker cb = aiWorkers.circuitBreaker(route);
            if (!cb.tryAcquirePermission()) {
                // 이전에는 여기서 그냥 return 해 통보를 통째로 버렸다(E1 의 두 번째 유실 경로).
                // 하필 AI 가 죽어 통보가 가장 많이 쌓이는 구간이었다. 이제는 행이 PENDING 으로 남아
                // 서킷이 닫힌 뒤 전달된다 — 서킷(빠른 실패)과 아웃박스(지연 후 전달)는 보완재다.
                log.warn("AI 서버 서킷브레이커 OPEN — 중단 요청 보류 (세션 ID: {})", sessionId);
                sessionMetrics.aiStopResult("skipped-circuit-open");
                return DispatchOutcome.RETRY;
            }

            long callStart = System.nanoTime();
            StopResponse response;
            try {
                response = aiWorkers.blockingStub(route).stopAnalysis(request);
            } catch (StatusRuntimeException e) {
                final long elapsedNanos = System.nanoTime() - callStart; // 서킷 리스너가 돌기 전에 확정
                cb.onError(elapsedNanos, TimeUnit.NANOSECONDS, e);
                sessionMetrics.aiCallLatency("stop", "grpc-error", elapsedNanos);
                sessionMetrics.aiStopResult("grpc-error");
                log.error("AI 서버 중단 실패 - sessionId: {}, status: {}", sessionId, e.getStatus());
                return DispatchOutcome.RETRY;
            } catch (RuntimeException e) {
                // gRPC 실패는 StatusRuntimeException 으로 오지만, 인터셉터·직렬화 등 그 바깥에서 나는
                // 예외도 있다. 여기서 안 잡으면 "예외를 던지지 않는다"는 이 메서드의 계약이 깨진다 —
                // 발행기가 그 예외를 RETRY 로 세긴 하지만(#759) 서킷브레이커엔 실패가 안 남고
                // 지표(aiStopResult)도 빠진다. 원인이 무엇이든 "지금은 실패, 나중에 재시도"가 맞다.
                final long elapsedNanos = System.nanoTime() - callStart; // 서킷 리스너가 돌기 전에 확정
                cb.onError(elapsedNanos, TimeUnit.NANOSECONDS, e);
                sessionMetrics.aiCallLatency("stop", "error", elapsedNanos);
                sessionMetrics.aiStopResult("error");
                log.error("AI 서버 중단 요청 중 예기치 못한 오류 - sessionId: {}", sessionId, e);
                return DispatchOutcome.RETRY;
            }

            // 서킷브레이커에는 성공으로 기록하는 게 맞다 — 판단 대상은 "AI 서비스가 살아있나"이지
            // "이 세션이 있었나"가 아니다. 세션을 잃은 AI도 새 분석은 정상 처리하므로, 여기서
            // 서킷을 열면 신규 startAnalysis 까지 막혀 더 나빠진다.
            final long elapsedNanos = System.nanoTime() - callStart; // 서킷 리스너가 돌기 전에 확정
            cb.onSuccess(elapsedNanos, TimeUnit.NANOSECONDS);
            sessionMetrics.aiCallLatency("stop", "ok", elapsedNanos);

            // 전송 층(응답이 왔나)과 업무 층(그 응답이 성공인가)은 별개다. AI는 세션 상태를 못 찾으면
            // gRPC 에러가 아니라 success=false 인 정상 응답을 준다(exercise_servicer.py StopAnalysis).
            if (response.getSuccess()) {
                sessionMetrics.aiStopResult("ok");
                log.info("AI 서버 응답: {}", response.getMessage());
                return DispatchOutcome.SENT;
            }

            // 회수분이면 이 success=false 를 «유실» 로 읽을 수 없다 (이슈 #152). 두 가지가 겹쳐
            // 있는데 응답만으로는 안 갈린다:
            //   (가) 첫 송신이 이미 정상 처리됐다 → 완료 콜백이 오는 중이다. 걷어내면 안 된다
            //   (나) AI 가 재시작 등으로 세션을 정말 잃었다 → 걷어내는 게 맞다
            //
            // 2026-08-12(#191): AI 가 종료한 세션 id 를 66초간 기억하게 되면서, 그 안에 온
            // 재송신은 여기까지 오지 않는다 — success=true 로 위 분기에서 SENT 로 끝난다.
            // 여기 남는 것은 «보유 기간을 넘겨 도착한 (가)» 와 «진짜 (나)» 이고, 둘은 여전히
            // 응답만으로 안 갈린다. 그래서 이 보수 분기를 떼면 안 된다 — 떼는 순간 늦게 온
            // 재송신이 정상 세션을 FAILED 로 뒤집는다.
            // (가) 에서 걷어내면 정상 세션이 FAILED 로 잠깐 뒤집히고, 무엇보다 «실패» 지표가
            // 거짓으로 올라간다. (나) 를 놓쳐도 타임아웃 스케줄러가 여전히 잡으므로 — 빠른 실패라는
            // 최적화만 포기하는 것이지 안전망이 사라지지는 않는다. 그래서 안 걷어내는 쪽이 안전하다.
            if (possiblyRedelivered) {
                sessionMetrics.aiStopResult("session-missing-redelivery");
                log.info("회수분 재송신에 세션 상태 없음 — 첫 송신이 이미 처리됐을 수 있어 세션을 "
                        + "건드리지 않는다 (sessionId: {}, 응답: {})", sessionId, response.getMessage());
                return DispatchOutcome.TERMINAL_FAILED;
            }

            sessionMetrics.aiStopResult("session-missing");
            log.warn("AI 에 세션 상태 없음 — 분석 결과 회수 불가 (sessionId: {}, 응답: {})",
                    sessionId, response.getMessage());
            finishWithoutAi(sessionId, "ai-session-missing");

            // 재시도해도 AI 는 그 세션을 영영 모른다 — 터미널이다. SENT 로 찍으면 실제 결과 유실을
            // "전송 성공"으로 위장하게 된다.
            return DispatchOutcome.TERMINAL_FAILED;
        }
    }

    /**
     * CompleteAnalysis 가 오지 않는 게 확정된 세션을 즉시 끝낸다 — 타임아웃 스케줄러
     * (시작시간+예상시간+버퍼)를 기다릴 이유가 없다.
     *
     * <p>저장된 회차(pose_data)가 있으면 그것만으로 <b>완료</b>시키고, 없을 때만 FAILED 로 걷는다. 스케줄러(#799)와 같은
     * 순서다 — 여기서 곧장 FAILED 로 걷으면 스케줄러가 손댈 기회가 없어, 앱을 끄고 나간 사람의 기록은 살아나고
     * 종료를 누른 사람의 기록은 묻힌다.
     *
     * @param source 지표 태그 — "같은 FAILED라도 어느 흐름이 걷었는지"가 운영상 다른 사건이므로
     *               호출부마다 구분한다({@link SessionMetrics#sessionTransition}).
     */
    private void finishWithoutAi(Long sessionId, String source) {
        try {
            if (sessionCompletionTx.completeFromPoseDataIfStillInProgress(
                    sessionId, LocalDateTime.now(clock), source + "-pose-data")) {
                log.warn("AI 결과 없이 pose_data 로 완료 (sessionId: {}, source: {})", sessionId, source);
                return;
            }
            if (sessionService.markAsFailedIfStillInProgress(sessionId, LocalDateTime.now(clock))) {
                sessionMetrics.sessionTransition(Status.FAILED, source);
            }
        } catch (ObjectOptimisticLockingFailureException e) {
            // 늦게 도착한 완료 콜백이 같은 세션을 동시에 갱신한 것 — 결과 데이터가 더 가치있으므로
            // 양보한다(markAsFailedIfStillInProgress 의 계약: "호출 측이 catch 하고 양보",
            // SessionService:248-249. 스케줄러도 같은 정책).
            sessionMetrics.optimisticLockConflict(source, "yield");
            log.info("세션 FAILED 처리 양보 — 완료 콜백 우선 (sessionId: {}, source: {})", sessionId, source);
        }
    }
}
