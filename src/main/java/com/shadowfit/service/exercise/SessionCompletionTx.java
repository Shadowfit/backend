package com.shadowfit.service.exercise;

import com.shadowfit.dto.report.RejectedAttemptProjection;
import com.shadowfit.global.observability.CorrelationIds;
import com.shadowfit.global.observability.SessionMetrics;
import com.shadowfit.model.exercise.Session;
import com.shadowfit.model.exercise.SessionSet;
import com.shadowfit.model.exercise.Status;
import com.shadowfit.model.exercise.SyncStats;
import com.shadowfit.model.group.GroupMemberStatus;
import com.shadowfit.model.outbox.OutboxEvent;
import com.shadowfit.repository.exercise.PoseDataRepository;
import com.shadowfit.repository.exercise.PoseDataRepository.RepSummaryProjection;
import com.shadowfit.repository.exercise.RejectedAttemptRepository;
import com.shadowfit.repository.exercise.SessionSetRepository;
import com.shadowfit.repository.exercise.SessionRepository;
import com.shadowfit.repository.group.GroupMemberRepository;
import com.shadowfit.repository.outbox.OutboxEventRepository;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.service.exercise.callback.SessionCompletion;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.time.Clock;

/**
 * {@code SessionService.completeSession} 이 위임하는 실제 완료 처리 — 별도 빈이라
 * {@code @Transactional}이 Spring 프록시를 정상적으로 타고, self 주입이 필요 없다
 * (이슈 #175: 자기호출은 AOP 프록시를 우회해 {@code @Transactional}이 조용히 무시된다).
 *
 * <p>낙관적 락 재시도 루프(트랜잭션 없음)는 {@code SessionService.completeSession} 에 남아있고,
 * 실제 반영(트랜잭션 하나)만 여기로 옮겼다 — "재시도는 트랜잭션 밖, 반영은 안"이라는 의도가
 * 이제 클래스 경계로 드러난다.
 */
@Component
@RequiredArgsConstructor
public class SessionCompletionTx {

    private final SessionRepository sessionRepository;
    private final PoseDataRepository poseDataRepository;
    private final com.shadowfit.service.report.DailyLogService dailyLogService;
    private final com.shadowfit.service.report.SessionReportWriter sessionReportWriter;
    private final SessionMetrics sessionMetrics;
    private final GroupMemberRepository groupMemberRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final SessionSetRepository sessionSetRepository;
    private final CalorieEstimator calorieEstimator;
    private final RejectedAttemptRepository rejectedAttemptRepository;
    private final SessionDeliveryService sessionDeliveryService;
    private final Clock clock; // «지금» 의 기준 — ClockConfig 빈(#640)
    private final com.shadowfit.service.report.llm.WeeklyReportStore weeklyReportStore;

    @Transactional
    public void applyComplete(SessionCompletion request) {
        Session session = sessionRepository.findById(request.sessionId())
                .orElseThrow(() -> new BusinessException(ErrorCode.SESSION_NOT_FOUND));

        // 싱크 통계는 AI 가 보낸 값을 쓰지 않고 pose_data 에서 직접 집계한다 (이슈 #75).
        // 세트 요약(V26)도 같은 rep 목록에서 나온다 — 한 번 읽어 둘 다 만든다.
        List<RepSummaryProjection> reps = poseDataRepository.findRepSummaries(session.getId(), session.getStartTime());
        // «미인정 시도»(V35) — 싱크 통계와 리포트에 들어가고 세트·횟수에는 안 들어간다. 한 번 읽어 둘 다 쓴다.
        List<RejectedAttemptProjection> rejectedAttempts = rejectedAttemptRepository.findSummariesBySessionId(session.getId());
        SyncStats sync = SessionSyncStats.resolve(session, reps, rejectedAttempts,
                request.totalReps(), request.avgSyncRate(), request.maxSyncRate(), request.minSyncRate());

        // 칼로리도 AI 값(calories_burned)을 쓰지 않는다 — AI 는 체중을 몰라 늘 0.0 을 보낸다
        // (exercise_servicer.py «칼로리 계산은 추후»). 체중을 가진 여기서 시작~완료 시각으로 추정하고,
        // 체중이 없으면 null(«측정 안 됨»)이다(CalorieEstimator). 완료 시각을 먼저 정해 두 값이 같은 구간을 보게 한다.
        // 사용자가 누른 종료 시각이 있으면 그것을 지킨다 — 콜백은 재시도로 최대 10분 늦을 수 있어(#799) 현재 시각을 쓰면
        // 그만큼 운동 시간·칼로리가 부풀려진다.
        // 초 단위로 자른다 — end_time 은 DATETIME 이라 소수 초가 반올림된다. 안 자르면 9분 59.6초가 일지에는 9분, 다시 셀 때는 10분이 된다(#1410).
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        LocalDateTime completedAt = session.getEndTime() == null ? now : reconciledCompletedAt(session, now);
        java.math.BigDecimal calories = calorieEstimator.estimate(
                session.getMember().getWeight(), session.getStartTime(), completedAt);

        // 멱등성: FastAPI가 응답 유실로 같은 결과를 재전송한 경우(2-1, 2-2) 첫 완료 시각/기록을 보존하고
        // 즉시 종료한다. 판정은 Session.complete 안에만 있다 — 여기서 미리 한 번 더 보면 위 집계
        // 쿼리를 아낄 수 있지만, 그러면 가드가 두 곳이 되고 엔티티 쪽 분기는 도달 불가능해진다.
        // 재전송은 드물고 그 쿼리는 인덱스 집계 하나라, 가드가 한 곳인 쪽을 택했다.
        boolean transitioned = session.complete(
                request.totalReps(),
                sync,
                calories,
                completedAt);
        if (!transitioned) {
            return;
        }

        // «측정 안 된 이유» (V37). AI 의 판정을 그대로 믿지 않고 **우리가 가진 기록과 맞을 때만** 남긴다 — AI 는 0회라고 했는데
        // pose_data·미인정 시도에 기록이 있으면(재부착·구버전 AI 등) 그 세션은 측정된 것이다. 사유를 남기면 앱이 «측정 안 됨» 으로 칠한다.
        boolean nothingRecorded = request.totalReps() == 0 && reps.isEmpty() && rejectedAttempts.isEmpty();
        session.recordMeasurementStatus(nothingRecorded
                ? request.measurementStatus()
                : null);

        // 프레임 입력 방식·관절 모델 (V43, 온디바이스 설계 §6) — 측정 여부와 상관없이 남긴다(어느 입력에서 측정이 안 됐는지도 지표다).
        session.recordAnalysisSource(
                request.analysisSource(),
                request.poseModel());
        session.recordJudgementRule(request.judgementRule());

        finishCompletion(session, reps, rejectedAttempts, calories, "ai-callback");
        // 어디서 빠졌는지 맞춰 본다(#1454). 완료 뒤에 온 좌표는 저장하지 않으므로 지금 읽은 회차가 마지막 값이다.
        sessionDeliveryService.compare(session, request.delivery(), request.totalReps(),
                reps.stream().map(RepSummaryProjection::getRepNumber).collect(java.util.stream.Collectors.toSet()));
    }

    /**
     * [타임아웃 리컨실리에이션] AI 완료 콜백이 끝내 안 온 세션을 <b>pose_data 만으로</b> 완료시킨다 (이슈 #799).
     *
     * <p><b>왜</b> — AI→Spring {@code CompleteAnalysis} 는 아웃박스가 아니라 AI 인메모리 재시도(3회, 약 19초)뿐이다.
     * Spring 이 그보다 오래 못 받으면(배포·재기동) 결과가 사라지고, 세션은 타임아웃 스케줄러가 FAILED 로 걷었다 —
     * 사용자가 실제로 한 반복이 pose_data 에 남아 있는데도 리포트·출석·피드가 안 생겼다. 싱크 통계·세트·리포트는
     * 원래부터 여기서 pose_data 로 계산하므로(#75) AI 결과 없이도 같은 값을 만들 수 있다.
     *
     * <p><b>AI 결과와 다른 점</b> — 횟수는 pose_data 의 rep 수다(AI 의 total_reps 가 아니다. 프레임 배치가 유실된 rep 은 빠질 수 있다).
     * 측정 사유는 비운다 — 기록이 있는 세션만 이 경로를 타므로 «측정됨» 이다. 그리고 {@code completedWithoutAi} 를 켜 앱이 구분해 보이게 한다.
     *
     * <p><b>기록이 없으면</b> {@code false} 를 돌려주고 아무것도 안 바꾼다 — 호출 측(스케줄러)이 예전대로 FAILED 로 걷는다.
     *
     * <p><b>AI 통보</b> — {@code failIfInProgress} 와 같은 규칙으로 STOP_ANALYSIS 를 같은 트랜잭션에 적재한다. AI 메모리의 세션 상태를
     * 지우기 위해서다. AI 가 그 통보에 {@code CompleteAnalysis} 로 답해도 {@link Session#complete} 의 멱등 가드가 걸러 이 완료가 남는다.
     * 사용자가 종료를 눌러 {@code endTime} 이 이미 있으면 그때 통보가 적재됐으므로 다시 넣지 않는다.
     *
     * <p><b>완료 시각</b> — {@code now}(스케줄러가 돈 시각)가 아니다. 그러면 유휴 대기 시간만큼 운동 시간·칼로리가 부풀려진다.
     * 사용자가 종료했으면 그 시각, 아니면 마지막 활동 시각을 쓴다.
     *
     * <p>AI 콜백과 동시에 돌면 낙관적 락 예외가 난다 — 호출 측이 잡고 양보한다(AI 결과 우선, 기존 계약).
     *
     * <p><b>부르는 곳</b> — 타임아웃 스케줄러({@code timeout-pose-data})와, 종료를 눌렀는데 AI 가 세션을 모른다고 답한
     * 경우({@code ai-session-missing-pose-data}, {@code AnalysisStopService.stop}).
     *
     * @param source 완료 전이 지표의 source 태그
     * @return 이번 호출이 완료시켰으면 {@code true}, IN_PROGRESS 가 아니거나 기록이 없으면 {@code false}
     */
    @Transactional
    public boolean completeFromPoseDataIfStillInProgress(Long sessionId, LocalDateTime now, String source) {
        Session session = sessionRepository.findById(sessionId).orElse(null);
        if (session == null || session.getStatus() != Status.IN_PROGRESS) {
            return false;
        }
        List<RepSummaryProjection> reps = poseDataRepository.findRepSummaries(session.getId(), session.getStartTime());
        List<RejectedAttemptProjection> rejectedAttempts = rejectedAttemptRepository.findSummariesBySessionId(session.getId());
        if (reps.isEmpty() && rejectedAttempts.isEmpty()) {
            return false;
        }
        // AI 값이 없으니 폴백(구버전 AI 분기)은 안 탄다 — totalReps 0 을 넘긴다.
        SyncStats sync = SessionSyncStats.resolve(session, reps, rejectedAttempts, 0, 0, 0, 0);

        boolean hadEndTime = session.getEndTime() != null;
        LocalDateTime completedAt = reconciledCompletedAt(session, now);
        java.math.BigDecimal calories = calorieEstimator.estimate(
                session.getMember().getWeight(), session.getStartTime(), completedAt);

        if (!session.complete(reps.size(), sync, calories, completedAt)) {
            return false;
        }
        session.recordMeasurementStatus(null);
        session.markCompletedWithoutAi();

        if (!hadEndTime) {
            outboxEventRepository.save(OutboxEvent.stopAnalysis(session.getId(), CorrelationIds.current()));
        }

        finishCompletion(session, reps, rejectedAttempts, calories, source);
        return true;
    }

    /** 리컨실리에이션의 완료 시각 — 사용자가 누른 종료 시각, 없으면 마지막 활동 시각, 둘 다 없거나 시작보다 앞서면 {@code now}. */
    static LocalDateTime reconciledCompletedAt(Session session, LocalDateTime now) {
        LocalDateTime candidate = session.getEndTime() != null ? session.getEndTime() : session.getLastActiveAt();
        if (candidate == null || candidate.isBefore(session.getStartTime()) || candidate.isAfter(now)) {
            return now.truncatedTo(ChronoUnit.SECONDS);
        }
        return candidate;
    }

    /** 완료 전이 뒤의 공통 반영 — AI 콜백과 리컨실리에이션이 같은 규칙으로 세트·일지·리포트·피드를 만든다. */
    private void finishCompletion(Session session, List<RepSummaryProjection> reps,
                                  List<RejectedAttemptProjection> rejectedAttempts,
                                  java.math.BigDecimal calories, String source) {
        sessionRepository.saveAndFlush(session);

        // 세트 표는 첫 완료 전이에서만 채워진다 — 위 멱등 가드 뒤라 재전송에 중복 INSERT 가 없다.
        // targetRepsPerSet 이 없는(세트 도입 전) 세션은 빈 목록이라 행이 안 생기고, 화면은 «1세트 x N회» 로 폴백한다.
        // 인정 반복(reps)만 넘긴다 — 세트 경계는 «인정 횟수가 목표에 닿는 순간» 이고 세트 평균도 인정 반복의 것이다(2026-10-21).
        List<SessionSet> sets = SessionSetAssembler.assemble(session, reps);
        if (!sets.isEmpty()) {
            sessionSetRepository.saveAll(sets);
        }

        int exerciseMinutes = (int) java.time.Duration.between(session.getStartTime(), session.getEndTime()).toMinutes();
        // 측정된 것이 없는 세션(카메라 가림·사람 미검출 등 — Session.isMeasured)은 일지의 «운동 시간·칼로리» 에 더하지 않는다.
        // 출석·연속 기록에서 이미 제외한 세션이라(2026-11-22 결정), 같은 세션이 «운동한 날» 로는 안 세어지면서 분·칼로리는 쌓이는
        // 어긋남이 없어야 한다. 칼로리는 체중×시간 추정이라 아무것도 못 쟀어도 숫자가 나오므로 특히 부풀려진다.
        // 아래 recomputeStats 쿼리도 같은 규칙이다(SQL 로 복제 — 바꿀 때 둘을 같이).
        // 칼로리가 null(체중 모름)이면 일지에는 0 을 더한다 — accumulateStats 가 접는다.
        if (session.isMeasured()) {
            dailyLogService.accumulateStats(session.getMember().getId(), session.getStartTime().toLocalDate(),
                    exerciseMinutes, calories);
        }

        sessionReportWriter.write(session, rejectedAttempts);

        // 일요일 밤에 시작해 월요일에 끝난 세션 — 그 사이 지난주 총평이 이 세션 없이 만들어졌을 수 있다.
        weeklyReportStore.discardForChangedDay(session.getMember().getId(), session.getStartTime().toLocalDate());

        enqueueGroupFeed(session);

        sessionMetrics.sessionTransition(Status.COMPLETED, source);
    }

    /**
     * 모임 자동 글은 여기서 쓰지 않고 아웃박스 행만 남긴다(social-cheer-and-group-feed.md §4-4 ②).
     * 그룹 애그리거트(행 잠금·seq 채번·멤버십 검사)를 완료 트랜잭션이 직접 만지면 세션 쪽이 그룹 쪽 규칙을
     * 알아야 하고, 그룹 N행 락을 리포트 계산까지 쥐게 된다. 피드 글은 «완료와 어긋나면 안 되는 불변식» 이
     * 아니라 «있어야 하는 결과» 라 발행기 tick 만큼 늦어도 아무것도 안 깨진다.
     *
     * <p>위 멱등 가드({@code complete()} 가 false 면 return)를 지난 뒤라 AI 콜백 재전송에도 행은 세션당
     * 1개다. 회원이 ACTIVE 그룹에 하나도 없으면 행을 안 만든다 — 대상 없음은 실패가 아니고, 그걸 FAILED 로
     * 세면 지표가 소음이 된다({@code NotificationWriter} 의 기기 없음과 같은 규칙).
     */
    private void enqueueGroupFeed(Session session) {
        if (groupMemberRepository.existsByMemberIdAndStatus(session.getMember().getId(), GroupMemberStatus.ACTIVE)) {
            outboxEventRepository.save(OutboxEvent.sessionCompleted(session.getId(), CorrelationIds.current()));
        }
    }
}
