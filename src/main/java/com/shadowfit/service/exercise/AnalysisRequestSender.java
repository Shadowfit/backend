package com.shadowfit.service.exercise;

import com.shadowfit.global.observability.CorrelationIds;
import com.shadowfit.global.observability.SessionMetrics;
import com.shadowfit.grpc.AnalyzeRequest;
import com.shadowfit.grpc.AnalyzeResponse;
import com.shadowfit.grpc.PoseDataRequest;
import com.shadowfit.model.exercise.ExerciseReference;
import com.shadowfit.model.exercise.Status;
import com.shadowfit.repository.exercise.ExerciseReferenceRepository;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** 세션이 커밋된 뒤 AI 에 분석 시작을 알린다. {@code @Async} 가 프록시를 타도록 {@link ExerciseAnalysisService} 와 다른 빈으로 둔다. */
@Service
@RequiredArgsConstructor
@Slf4j
public class AnalysisRequestSender {

    private final ExerciseReferenceRepository referenceRepository;
    private final SessionService sessionService;
    private final SessionMetrics sessionMetrics;
    private final AiWorkers aiWorkers;
    private final Clock clock; // «지금» 의 기준 — ClockConfig 빈(#640)

    /**
     * [STEP 3: 비동기 gRPC 데이터 전송]
     * DB에서 기준 좌표(Reference)를 조회하여 FastAPI 서버로 전송합니다.
     *
     * <p>{@code @Transactional(readOnly = true)} 를 두지 않는다 — 서킷이 열렸을 때 아래 {@code markAsFailedIfStillInProgress} 가 그
     * 읽기 전용 트랜잭션에 합류해, FAILED 가 저장되지 않고 지표만 올랐다(2026-12-25).
     */
    @Async("applicationTaskExecutor")
    public void send(AnalysisStartCommand command) {
        Long sessionId = command.sessionId();
        SessionTargets targets = command.targets();
        // 여기는 이미 @Async 워커 스레드 — cid 는 AsyncConfig 의 TaskDecorator 가 넘겨줬고,
        // 세션 id 는 이 흐름의 시작점인 여기서 얹는다.
        try (CorrelationIds.Scope ignored = CorrelationIds.withSession(sessionId)) {
            log.info("비동기 분석 요청 시작 - 세션 ID: {}", sessionId);

            List<ExerciseReference> referencePoses = referenceRepository.findByExerciseId(command.exerciseId());

            // nonce 는 호출부에서 인자로 받는다 — 여기서 세션을 다시 읽지 않는 것은 쿼리 하나를
            // 아끼려는 게 아니라, «클라에 나간 값» 과 «AI 에 가는 값» 이 같은 한 곳에서 나오게
            // 하려는 것이다. 여기서 다시 읽으면 두 경로가 서로 다른 시점의 행을 볼 수 있다.
            //
            // proto3 라 null 은 못 싣는다. 빈 문자열이 곧 «없음» 이고, AI 는 그것을 compat 통과로
            // 읽는다 (#187 1단계). 이 경로로 만든 세션은 항상 값이 있으므로 실제로는 안 비지만,
            // 재부착 경로에는 배포 전 세션이 올 수 있다.
            AnalyzeRequest.Builder requestBuilder = AnalyzeRequest.newBuilder()
                    .setExerciseId(command.exerciseId())
                    .setSessionId(sessionId)
                    .setReferenceSource(command.referenceSource())
                    .setPersona(command.persona())
                    .setSessionNonce(command.sessionNonce() == null ? "" : command.sessionNonce())
                    .setDepthMode(command.depthMode() == null ? "" : command.depthMode())
                    // ② (lunge-and-set-backend.md §4): 종목 코드·세트 목표. AI 가 아직 안 읽어도 proto3 기본값이라 무해.
                    .setExerciseCode(targets.exerciseCode())
                    .setTargetRepsPerSet(targets.targetRepsPerSet())
                    .setTargetSets(targets.targetSets())
                    // 판정 기준 한 쌍(V34, proto 11·12). 시작 응답(StartedSession)에 나간 것과 같은 값이다.
                    .setSyncGoodThreshold(targets.syncGoodThreshold())
                    .setSyncWarnThreshold(targets.syncWarnThreshold())
                    // 입력 방식(proto 13, 2026-12-17). 생략 = 빈 문자열. 사진 방식이 없어진 뒤로 AI 는 로그에만 남긴다.
                    .setInputSource(command.inputSource() == null ? "" : command.inputSource().wire());

            for (ExerciseReference ref : referencePoses) {
                requestBuilder.addReferencePoses(PoseDataRequest.newBuilder()
                        .setTimestampSec(ref.getTimestampSec())
                        .setJointCoordinates(ref.getJointCoordinates())
                        .build());
            }

            long route = aiWorkers.routeKeyFor(sessionId);
            CircuitBreaker cb = aiWorkers.circuitBreaker(route);
            if (!cb.tryAcquirePermission()) {
                log.warn("AI 서버 서킷브레이커 OPEN — 분석 시작 요청 스킵 (세션 ID: {})", sessionId);
                // 스킵된 세션을 IN_PROGRESS로 방치하면 SessionTimeoutScheduler 버퍼(기본 30분+)가
                // 돌 때까지 사용자가 응답 없는 세션을 붙들고 있게 됨 — AI가 이미 죽은 걸 아는
                // 상황이니 여기서 바로 FAILED 처리해서 사용자 피드백을 앞당긴다.
                if (sessionService.markAsFailedIfStillInProgress(sessionId, LocalDateTime.now(clock))) {
                    sessionMetrics.sessionTransition(Status.FAILED, "circuit-open");
                }
                return;
            }
            long callStart = System.nanoTime();

            aiWorkers.asyncStub(route).startAnalysis(requestBuilder.build(), CorrelationIds.preserving(new StreamObserver<AnalyzeResponse>() {
                @Override
                public void onNext(AnalyzeResponse value) {
                    final long elapsedNanos = System.nanoTime() - callStart; // 서킷 리스너가 돌기 전에 확정
                    cb.onSuccess(elapsedNanos, TimeUnit.NANOSECONDS);
                    sessionMetrics.aiCallLatency("start", "ok", elapsedNanos);
                    log.info("FastAPI 응답 수신 - 세션: {}", value.getSessionId());
                }
                @Override
                public void onError(Throwable t) {
                    // INVALID_ARGUMENT 는 «AI 가 아프다» 가 아니라 «이 요청이 틀렸다» 다.
                    // ai-server 가 분석기 없는 종목을 거절할 때 이 코드로 온다(이슈 #147).
                    // 서킷에 실패로 기록하면 관리자가 잘못 켠 종목을 사용자가 몇 번 시도하는
                    // 것만으로 서킷이 열려(sliding=10·min=5·threshold=50%) **정상 스쿼트 세션까지
                    // 10초간 막힌다.** 건강 신호가 아니므로 권한만 반납하고 집계에서 뺀다.
                    // 경과시간은 서킷브레이커를 건드리기 «전에» 확정한다. cb.onError 는 상태 전이 리스너(재부착 큐잉:
                    // 세션 조회·아웃박스 저장)를 동기로 부를 수 있어서, 그 뒤에 다시 읽으면 gRPC 왕복 시간에
                    // Spring 의 DB 지연이 섞여 «AI 가 느리다» 로 기록된다.
                    final long elapsedNanos = System.nanoTime() - callStart;
                    if (isClientRejection(t)) {
                        cb.releasePermission();
                        sessionMetrics.aiCallLatency("start", "rejected", elapsedNanos);
                        log.error("AI 가 요청을 거절했다 (세션 {}): {}", sessionId, t.getMessage());
                    } else {
                        cb.onError(elapsedNanos, TimeUnit.NANOSECONDS, t);
                        sessionMetrics.aiCallLatency("start", "grpc-error", elapsedNanos);
                        log.error("gRPC 통신 장애: {}", t.getMessage());
                    }
                    // 이 한 번의 호출이 실패한 것(장애가 죽 이어져 서킷이 OPEN 되기 전이라도)도
                    // 사용자 입장에선 응답 없는 세션이므로 동일하게 즉시 FAILED 처리.
                    //
                    // notifyAi=true — gRPC 에러는 "실패"가 아니라 "모름"이다. 연결이 아예 안 됐을
                    // 수도 있지만, AI 가 요청을 받아 SessionState 를 만들고 응답만 못 돌아왔을 수도
                    // 있다. 후자면 통보하지 않는 한 그 상태가 그대로 남는다 (이슈 #98). 헛방이어도
                    // AI 가 success=false 를 주고 TERMINAL_FAILED 로 한 번에 끝나므로 안전한 쪽이다.
                    // (서킷 OPEN 분기는 반대다 — 거긴 아예 보내지 않았으므로 통보하지 않는다.)
                    if (sessionService.markAsFailedIfStillInProgress(sessionId, LocalDateTime.now(clock), true)) {
                        sessionMetrics.sessionTransition(Status.FAILED, "grpc-error");
                    }
                }
                @Override
                public void onCompleted() {
                    log.info("FastAPI 전송 완료");
                }
            }));
        }
    }

    /**
     * AI 가 «내려갔다» 가 아니라 «이 요청을 거절했다» 인가.
     *
     * <p>둘을 가르는 이유는 서킷브레이커 집계다. 서킷은 <b>상대의 건강</b>을 재는 장치인데,
     * 요청이 틀려서 거절당한 것은 상대가 멀쩡하다는 증거에 가깝다. 같이 세면 관리자가 잘못
     * 켠 종목(이슈 #147) 하나 때문에 서킷이 열려 <b>정상 종목까지 막힌다</b>.
     *
     * <p>{@code INVALID_ARGUMENT} 하나만 본다. {@code UNAVAILABLE}·{@code DEADLINE_EXCEEDED}
     * 등은 그대로 건강 신호로 남겨야 한다 — 넓게 잡으면 진짜 장애를 서킷이 못 보게 된다.
     *
     * <p>{@code io.grpc.Status} 를 import 하지 않고 완전한 이름을 쓰는 이유 — 이 파일은 이미
     * 세션 상태 {@code com.shadowfit.model.exercise.Status} 를 import 하고 있어 단순 이름이
     * 충돌한다.
     */
    private boolean isClientRejection(Throwable t) {
        return t instanceof StatusRuntimeException e
                && e.getStatus().getCode() == io.grpc.Status.Code.INVALID_ARGUMENT;
    }
}
