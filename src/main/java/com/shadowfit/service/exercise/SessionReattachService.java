package com.shadowfit.service.exercise;

import com.shadowfit.dto.exercises.session.ReattachSessionResponseDto;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.global.observability.CorrelationIds;
import com.shadowfit.global.observability.SessionMetrics;
import com.shadowfit.grpc.ReattachRequest;
import com.shadowfit.grpc.ReattachResponse;
import com.shadowfit.model.outbox.DispatchOutcome;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.grpc.StatusRuntimeException;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.concurrent.TimeUnit;

/** 진행 중인 세션을 AI 에 다시 붙인다 — 사용자의 이어하기와, 워커 장애 뒤의 자동 재연결. */
@Service
@RequiredArgsConstructor
@Slf4j
public class SessionReattachService {

    private final ReattachRequestBuilder reattachRequestBuilder;
    private final ReattachQueue reattachQueue;
    private final SessionMetrics sessionMetrics;
    private final AiWorkers aiWorkers;

    // 서킷브레이커 OPEN 자동 재부착 (#581, ai-channel-pool-hardening.md §3-1 ㄴ).
    // 워커 i 가 죽으면(entrypoint.sh 의 wait -n 로 컨테이너 전체가 같이 죽는다) 그
    // 워커로 가던 호출이 연달아 실패해 이 서킷이 OPEN 된다 — 그 전이 자체를 "장애 감지"로 쓴다.
    @PostConstruct
    void reattachWhenCircuitOpens() {
        aiWorkers.onCircuitOpen(reattachQueue::enqueueForWorker);
    }

    /**
     * [STEP 3-R: 세션 재부착] 이미 IN_PROGRESS 인 세션의 AI 분석 상태를 DB 값으로 되살린다.
     * (이슈 #59 2단계, docs/decisions/session-resume-and-ai-state.md)
     *
     * <p>[왜 필요한가] 세션 row 는 MySQL 에 있는데 분석 상태는 AI 프로세스 메모리에만 있다. 앱이
     * 재시작하면 클라가 sessionId 를 잃고(1단계 {@code GET /sessions/active} 로 되찾는다), AI 가
     * 재시작하면 상태 자체가 증발한다. 둘 중 어느 쪽이든 DB 는 멀쩡히 IN_PROGRESS 라 클라는 이어할 수
     * 있다고 믿는데 AI 는 프레임을 전부 거부한다.
     *
     * <p>[왜 동기인가] {@link AnalysisRequestSender#send}(시작)는 fire-and-forget 이어도 됐다 —
     * 클라는 어차피 프레임을 보내기 시작하면 되니까. 재부착은 <b>다르다.</b> 클라가 "이어할 수 있는지"를
     * 알아야 프레임을 보낼지 새로 시작할지 정한다. 성공/실패가 곧 응답이라 블로킹 스텁을 쓴다.
     * 사용자 요청 스레드가 최대 {@code AiChannelPool.CALL_TIMEOUT_SECONDS} 대기하지만, 재부착은 세션당 드물게
     * 일어나는 복구 경로라 상시 처리량에 영향을 주지 않는다.
     *
     * <p>[실패 시 세션을 FAILED 로 바꾸지 않는 이유] 시작 경로는 AI 가 죽으면 즉시 FAILED 로 돌려
     * 사용자를 풀어준다(응답 없는 빈 세션을 붙들고 있을 이유가 없으므로). 재부착은 반대다 — 되살릴 수
     * 있는 rep 이 pose_data 에 이미 쌓여 있는데 일시적 gRPC 실패로 세션을 걷어버리면, <b>이 기능이
     * 지키려던 것을 이 기능이 없애는</b> 셈이 된다. 503 으로 돌려주고 세션은 그대로 둔다. 재시도는
     * 멱등하고(AI 쪽 already_active 가드), 방치되더라도 타임아웃 스케줄러가 상한을 준다.
     *
     * <p>[왜 트랜잭션 밖에서 gRPC 를 하는가] DB 작업은 {@link ReattachRequestBuilder#build} 안에서 끝내고
     * 커넥션을 반납한 뒤에 gRPC 를 호출한다. 한 트랜잭션 안에서 호출하면 커넥션을 쥔 채로 최대
     * {@code AiChannelPool.CALL_TIMEOUT_SECONDS} 를 기다리게 되어, AI 가 느려지는 순간 <b>재부착과 무관한
     * 요청까지</b> 풀 고갈로 막힌다(풀 15, connection-timeout 30초). 재부착은 드물지만 <b>몰릴 때
     * 몰린다</b> — AI 재시작 직후에는 살아있던 세션들이 한꺼번에 들어온다. 이슈 #76.
     *
     * @return 복원 결과. {@code alreadyActive} 면 AI 상태가 살아있어 아무것도 하지 않은 것이다.
     * @throws BusinessException 검증 실패는 {@code SessionService.findReattachableSession} 계약을 따르고,
     *                           AI 연결 실패는 {@code SESSION_REATTACH_UNAVAILABLE}
     */
    public ReattachSessionResponseDto reattachSession(Long sessionId, Long currentMemberId) {
        try (CorrelationIds.Scope ignored = CorrelationIds.withSession(sessionId)) {
            // ReattachRequestBuilder 는 별도 빈이라 @Transactional 이 그 빈 자신의 프록시를 타고
            // 정상 적용된다 — self 주입 없이도 걸린다(이슈 #175).
            ReattachRequest request = reattachRequestBuilder.build(sessionId, currentMemberId);
            // ↑ 여기서 트랜잭션이 끝나고 커넥션이 반납된다. 아래 gRPC 는 커넥션을 쥐지 않는다.

            long route = aiWorkers.routeKeyFor(sessionId);
            CircuitBreaker cb = aiWorkers.circuitBreaker(route);
            if (!cb.tryAcquirePermission()) {
                log.warn("AI 서버 서킷브레이커 OPEN — 재부착 실패 (세션 ID: {})", sessionId);
                throw new BusinessException(ErrorCode.SESSION_REATTACH_UNAVAILABLE);
            }

            long callStart = System.nanoTime();
            ReattachResponse response;
            try {
                response = aiWorkers.blockingStub(route).reattachAnalysis(request);
            } catch (StatusRuntimeException e) {
                final long elapsedNanos = System.nanoTime() - callStart; // 서킷 리스너가 돌기 전에 확정
                cb.onError(elapsedNanos, TimeUnit.NANOSECONDS, e);
                sessionMetrics.aiCallLatency("reattach", "grpc-error", elapsedNanos);
                log.error("재부착 gRPC 통신 장애 - 세션 ID: {}, 사유: {}", sessionId, e.getMessage());
                throw new BusinessException(ErrorCode.SESSION_REATTACH_UNAVAILABLE);
            }
            final long elapsedNanos = System.nanoTime() - callStart; // 서킷 리스너가 돌기 전에 확정
            cb.onSuccess(elapsedNanos, TimeUnit.NANOSECONDS);
            sessionMetrics.aiCallLatency("reattach", "ok", elapsedNanos);

            if (!response.getSuccess()) {
                // AI 가 요청은 받았으나 상태를 못 만든 경우(기준 좌표 파싱 실패 등). 통신은 성공했으므로
                // 서킷에는 실패로 치지 않되, 사용자에겐 같은 "지금은 못 이어한다"로 보인다.
                log.warn("AI 가 재부착을 거절 - 세션 ID: {}, 사유: {}", sessionId, response.getMessage());
                throw new BusinessException(ErrorCode.SESSION_REATTACH_UNAVAILABLE);
            }

            log.info("세션 재부착 완료 - 세션 ID: {}, rep: {}, 이미활성: {}",
                    sessionId, response.getRepCount(), response.getAlreadyActive());

            // rep 수는 AI 응답을 신뢰한다 — already_active 면 살아있던 상태의 현재 값이 진실이고,
            // 그때 DB 값은 아직 넘어오지 않은 진행 중 rep 만큼 뒤처져 있을 수 있다.
            // 클라가 세션을 잃었다 재부착으로 돌아오는 경우가 있으므로 nonce 도 같이 돌려준다.
            // 값의 출처는 방금 조립한 요청이다 — DB 를 다시 읽지 않아야 AI 에 보낸 값과 같음이 보장된다.
            // 빈 문자열(배포 전 세션)은 null 로 돌려준다 — «없음» 을 JSON 에서 빈 문자열로 흉내내면
            // 클라가 그걸 동봉해 «틀린 nonce» 가 된다.
            String reattachNonce = request.getSessionNonce().isEmpty() ? null : request.getSessionNonce();
            // 판정 기준도 같은 이유로 요청에서 꺼낸다 — 이어하기 화면이 칠하는 기준 = AI 가 다시 세운 상태의 기준.
            // 미인정 시도 수는 AI 응답에 없어 요청에 실은 DB 값을 그대로 돌려준다(V35) — 앱의 «미인정 N회» = AI 가 이어 셀 시작값.
            return ReattachSessionResponseDto.of(
                    sessionId, response.getRepCount(), request.getInitialRejectedCount(),
                    response.getAlreadyActive(), reattachNonce,
                    (int) route,
                    request.getSyncGoodThreshold(), request.getSyncWarnThreshold());
        }
    }

    /**
     * 아웃박스 발행기가 호출하는 재부착 실행부(#581). {@link #reattachSession}(사용자 요청,
     * 동기, 예외로 실패를 알림)과 대칭이지만 계약이 다르다 — 여기는 예외를 던지지 않고
     * {@link DispatchOutcome} 으로만 답한다({@link AnalysisStopService#stop} 와 같은 이유).
     *
     * @return SENT(재부착 성공, already_active 포함. 그사이 세션이 끝나 할 일이 없어진 경우도 — #1710) ·
     *         RETRY(서킷 OPEN·gRPC 오류, 나중에 재시도) ·
     *         TERMINAL_FAILED(진행 중인데 허용 시간이 지났거나, AI 가 명시적으로 거절)
     */
    public DispatchOutcome reattachFromOutbox(Long sessionId) {
        try (CorrelationIds.Scope ignored = CorrelationIds.withSession(sessionId)) {
            ReattachRequest request;
            try {
                request = reattachRequestBuilder.buildById(sessionId);
            } catch (BusinessException e) {
                sessionMetrics.aiReattachResult("not-reattachable");
                log.info("자동 재부착 대상 아님 - 세션 ID: {}, 사유: {}", sessionId, e.getMessage());
                // SESSION_NOT_FOUND(이미 끝남·종료 요청됨·삭제됨) — 적재한 뒤에 세션이 끝난 낡은 명령이다.
                // 잃은 것이 없으므로 FAILED 로 남기면 OutboxFailedNew 알람만 울린다(#1710).
                // SESSION_REATTACH_EXPIRED 는 진행 중인 채로 시간이 지난 것이라 계속 FAILED 로 남긴다.
                return e.getErrorCode() == ErrorCode.SESSION_NOT_FOUND
                        ? DispatchOutcome.SENT
                        : DispatchOutcome.TERMINAL_FAILED;
            }

            long route = aiWorkers.routeKeyFor(sessionId);
            CircuitBreaker cb = aiWorkers.circuitBreaker(route);
            if (!cb.tryAcquirePermission()) {
                sessionMetrics.aiReattachResult("circuit-open");
                return DispatchOutcome.RETRY;
            }

            long callStart = System.nanoTime();
            ReattachResponse response;
            try {
                response = aiWorkers.blockingStub(route).reattachAnalysis(request);
            } catch (StatusRuntimeException e) {
                final long elapsedNanos = System.nanoTime() - callStart; // 서킷 리스너가 돌기 전에 확정
                cb.onError(elapsedNanos, TimeUnit.NANOSECONDS, e);
                sessionMetrics.aiCallLatency("reattach", "grpc-error", elapsedNanos);
                sessionMetrics.aiReattachResult("grpc-error");
                log.warn("자동 재부착 gRPC 실패 - 세션 ID: {}, 사유: {}", sessionId, e.getMessage());
                return DispatchOutcome.RETRY;
            }
            final long elapsedNanos = System.nanoTime() - callStart; // 서킷 리스너가 돌기 전에 확정
            cb.onSuccess(elapsedNanos, TimeUnit.NANOSECONDS);
            sessionMetrics.aiCallLatency("reattach", "ok", elapsedNanos);

            if (!response.getSuccess()) {
                // 통신은 성공했는데 AI 가 상태를 못 만든 경우(기준 좌표 파싱 실패 등) — 재시도해도
                // 같은 결과다. reattachSession(사용자 경로)과 대칭 판단.
                sessionMetrics.aiReattachResult("ai-rejected");
                log.warn("AI 가 자동 재부착을 거절 - 세션 ID: {}, 사유: {}", sessionId, response.getMessage());
                return DispatchOutcome.TERMINAL_FAILED;
            }

            sessionMetrics.aiReattachResult(response.getAlreadyActive() ? "already-active" : "ok");
            log.info("자동 재부착 완료 - 세션 ID: {}, rep: {}, 이미활성: {}",
                    sessionId, response.getRepCount(), response.getAlreadyActive());
            return DispatchOutcome.SENT;
        }
    }
}
