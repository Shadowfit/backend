package com.shadowfit.service.exercise;

import com.shadowfit.global.observability.CorrelationIds;
import com.shadowfit.global.observability.SessionMetrics;
import com.shadowfit.model.exercise.Session;
import com.shadowfit.model.exercise.Status;
import com.shadowfit.repository.exercise.SessionRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 운동 세션 타임아웃 관리 스케줄러
 *
 * 네트워크 장애로 FastAPI로부터 분석 결과를 받지 못한 세션을 자동으로 실패 처리합니다.
 * 예상 운동시간 + 버퍼 시간 이상 IN_PROGRESS 상태가 유지되면 FAILED로 변경합니다.
 *
 * [동시성 정책]
 * 타임아웃 직전에 FastAPI가 완료 결과를 보내올 수 있으므로 Session 엔티티에 @Version 으로
 * 낙관적 락을 걸어두었고, 충돌 발생 시 본 스케줄러는 양보합니다 (FastAPI 결과 우선).
 * 목록을 읽은 뒤 좌표가 다시 들어온 세션은 닫지 않습니다. 서버가 잠금 시간(5분)보다 오래 멈췄다 깨어나면 목록이 낡기 때문입니다(#1562).
 */
@Slf4j
@Service
public class SessionTimeoutScheduler {

    private final SessionRepository sessionRepository;
    private final SessionService sessionService;
    private final SessionCompletionTx sessionCompletionTx;
    /** 지표의 scheduler 태그 값 — 알람 규칙이 이 이름을 쓴다. */
    static final String SCHEDULER_NAME = "session-timeout";
    /** 이 스케줄러가 남긴 종료 통보의 cid 앞부분. 관리자 시간표가 «시간 초과» 를 이걸로 알아본다. */
    static final String CID_PREFIX = "timeout-sweep";

    private final SessionMetrics sessionMetrics;
    private final Integer idleMinutes;
    private final Integer defaultBufferMinutes;
    /** 타임아웃 판정의 «지금»(#640) — 시험이 경계 시각을 고정할 수 있게. */
    private final Clock clock;
    private final TransactionOperations tx;

    public SessionTimeoutScheduler(SessionRepository sessionRepository,
                                   SessionService sessionService,
                                   SessionCompletionTx sessionCompletionTx,
                                   SessionMetrics sessionMetrics,
                                   @Value("${exercise.session.timeout.idle-minutes:10}") Integer idleMinutes,
                                   @Value("${exercise.session.timeout.default-buffer-minutes:30}") Integer bufferMinutes,
                                   Clock clock,
                                   TransactionOperations tx) {
        this.tx = tx;
        this.sessionRepository = sessionRepository;
        this.sessionService = sessionService;
        this.sessionCompletionTx = sessionCompletionTx;
        this.sessionMetrics = sessionMetrics;
        this.idleMinutes = idleMinutes;
        this.defaultBufferMinutes = bufferMinutes;
        this.clock = clock;
        // 게이지를 기동 시각으로 만들어 둔다 — 첫 tick 전에도 «마지막 성공 이후 경과» 를 계산할 수 있게.
        this.sessionMetrics.registerScheduler(SCHEDULER_NAME);
    }

    /**
     * 매 1분마다 타임아웃된 세션을 확인하고 FAILED 상태로 변경합니다.
     *
     * 타임아웃 계산식:
     * 타임아웃시간 = 세션 시작시간 + (예상 운동시간 + 버퍼시간)
     */
    // 서버가 둘 이상이어도 한 곳에서만 돈다(문서 38 D7, SchedulerLockConfig). 1분 주기라 최대 잠금은 5분 — 그보다 오래 걸리면 다음 tick 이 대신한다.
    @SchedulerLock(name = "sessionTimeout", lockAtMostFor = "PT5M", lockAtLeastFor = "PT10S")
    @Scheduled(fixedDelayString = "${exercise.session.timeout.check-interval-minutes:1}m",
               initialDelayString = "30s")
    public void checkAndTimeoutSessions() {
        // 스케줄러는 들어오는 요청이 없어 물려받을 correlation id 가 없다 — tick 1회를 하나의 흐름으로
        // 보고 스스로 발급한다. 그러면 AI 콜백(cid 다름)과 이 tick 이 같은 sessionId 를 건드린 로그가
        // "다른 cid + 같은 sessionId" 로 남아, 경쟁이 실제로 일어난 순간을 사후에 짚을 수 있다.
        // (try-with-resources 는 catch 보다 자원을 먼저 닫으므로, 실패 로그가 cid 를 잃지 않도록
        //  스코프를 바깥에 두고 try/catch 를 안쪽에 둔다.)
        try (CorrelationIds.Scope tick = CorrelationIds.startTask(CID_PREFIX)) {
            sweep();
        }
    }

    private void sweep() {
        // tick 결과 — 예외를 삼키는 구조라 이 값을 밖으로 내보내지 않으면 스케줄러가 죽어도 아무 신호가 없다(T2).
        String outcome = "error";
        boolean itemErrors = false;
        try {
            log.debug("세션 타임아웃 체크 시작 - 버퍼시간: {}분", defaultBufferMinutes);

            // #207 — 엔티티 전체(findByStatus)가 아니라 판정에 필요한 컬럼만 실은 프로젝션.
            List<SessionRepository.TimeoutCandidate> candidates =
                    sessionRepository.findTimeoutCandidatesByStatus(Status.IN_PROGRESS);

            if (candidates.isEmpty()) {
                log.debug("타임아웃 체크 대상 세션 없음");
                outcome = "success";
                return;
            }

            LocalDateTime now = LocalDateTime.now(clock);
            int timeoutCount = 0;
            int yieldedCount = 0;
            int reconciledCount = 0;

            for (SessionRepository.TimeoutCandidate candidate : candidates) {
                LocalDateTime lastActiveAt = candidate.getLastActiveAt();
                LocalDateTime startTime = candidate.getStartTime();
                int expectedDurationMinutes = candidate.getExpectedDurationMinutes();

                // 식은 Session 이 갖는다(정적 버전) — 재부착 허용 판정(SessionService.findReattachableSession)
                // 이 같은 식을 써야 두 기준이 어긋나지 않는다(이슈 #59 2단계). 프로젝션 경로도 엔티티
                // 인스턴스 경로와 같은 스태틱 메서드를 그대로 호출한다.
                LocalDateTime timeoutThreshold = Session.timeoutThreshold(
                        lastActiveAt, startTime, expectedDurationMinutes, idleMinutes, defaultBufferMinutes);

                if (!Session.isTimedOutAt(now, lastActiveAt, startTime, expectedDurationMinutes,
                        idleMinutes, defaultBufferMinutes)) {
                    continue;
                }

                try (CorrelationIds.Scope perSession = CorrelationIds.withSession(candidate.getId())) {
                    try {
                        // notifyAi=true — 걷어가는 세션은 AI 에 상태가 살아있을 수 있다. 통보하지
                        // 않으면 그 상태가 프로세스 재시작까지 남고, CompleteAnalysis 가 오지 않아
                        // pose_data 에 rep 이 있는데도 리포트가 안 만들어진다 (이슈 #98).
                        // #799 — FAILED 로 걷기 전에, 기록(pose_data)이 남은 세션은 그것만으로 완료시킨다.
                        // AI 완료 콜백이 재시도를 다 쓰고 사라진 경우 사용자가 한 운동이 FAILED 로 묻히지 않게.
                        Closed closed = tx.execute(s -> close(candidate, now));
                        if (closed == Closed.ACTIVE_AGAIN) {
                            log.info("세션 타임아웃 건너뜀 - 세션 ID: {} (목록을 읽은 뒤 다시 활동했다)", candidate.getId());
                            continue;
                        }
                        if (closed == Closed.COMPLETED) {
                            log.warn("세션 타임아웃 — AI 결과 없이 pose_data 로 완료 - 세션 ID: {}, 멤버: {}, 운동: {}",
                                    candidate.getId(), candidate.getMemberId(), candidate.getExerciseName());
                            reconciledCount++;
                            continue;
                        }
                        if (closed == Closed.FAILED) {
                            log.warn("세션 타임아웃 처리 - 세션 ID: {}, 멤버: {}, 운동: {}, 시작시간: {}, 타임아웃기준: {}",
                                    candidate.getId(),
                                    candidate.getMemberId(),
                                    candidate.getExerciseName(),
                                    startTime,
                                    timeoutThreshold);
                            timeoutCount++;
                            sessionMetrics.sessionTransition(Status.FAILED, "timeout-scheduler");
                        }
                    } catch (ObjectOptimisticLockingFailureException e) {
                        // FastAPI 완료 콜백이 동시에 같은 세션을 갱신함. 결과 데이터가 더 가치있으므로 양보.
                        yieldedCount++;
                        sessionMetrics.optimisticLockConflict("timeout-scheduler", "yield");
                        log.info("세션 타임아웃 양보 - 세션 ID: {} (FastAPI 결과 우선)", candidate.getId());
                    } catch (Exception e) {
                        itemErrors = true;
                        log.error("세션 {} 타임아웃 처리 실패", candidate.getId(), e);
                    }
                }
            }

            if (timeoutCount > 0 || yieldedCount > 0 || reconciledCount > 0) {
                log.info("세션 타임아웃 처리 완료 - FAILED 전환: {}건, pose_data 로 완료: {}건, FastAPI 양보: {}건",
                        timeoutCount, reconciledCount, yieldedCount);
            }

            outcome = itemErrors ? "partial" : "success";

        } catch (Exception e) {
            log.error("세션 타임아웃 체크 중 에러 발생", e);
        } finally {
            sessionMetrics.schedulerTick(SCHEDULER_NAME, outcome);
        }
    }

    private enum Closed { ACTIVE_AGAIN, COMPLETED, FAILED, ALREADY_CLOSED }

    /** 활동 확인과 닫기를 한 트랜잭션으로 묶는다 — 확인한 뒤 닫기 전에 들어온 좌표는 행 잠금을 기다린다. */
    private Closed close(SessionRepository.TimeoutCandidate candidate, LocalDateTime now) {
        Long id = candidate.getId();
        if (sessionRepository.lockAndCheckActiveSince(id, candidate.getLastActiveAt())) {
            return Closed.ACTIVE_AGAIN;
        }
        if (sessionCompletionTx.completeFromPoseDataIfStillInProgress(id, now, "timeout-pose-data")) {
            return Closed.COMPLETED;
        }
        return sessionService.markAsFailedIfStillInProgress(id, now, true) ? Closed.FAILED : Closed.ALREADY_CLOSED;
    }
}