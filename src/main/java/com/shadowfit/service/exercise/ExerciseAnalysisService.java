package com.shadowfit.service.exercise;

import com.shadowfit.dto.exercises.VideoRequestDto;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.model.exercise.Session;
import com.shadowfit.model.member.Member;
import com.shadowfit.repository.exercise.ExercisesRepository;
import com.shadowfit.repository.member.MemberRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;

/** 운동 세션을 만들고, 커밋된 뒤 AI 분석을 시작시킨다. */
@Service
@RequiredArgsConstructor
public class ExerciseAnalysisService {

    private final ExercisesRepository exercisesRepository;
    private final MemberRepository memberRepository;
    private final SessionService sessionService;
    private final AnalysisRequestSender analysisRequestSender;
    private final AiWorkers aiWorkers;
    private final MaintenanceWindow maintenanceWindow;

    /**
     * 세션 시작이 클라에 돌려줘야 하는 것.
     *
     * <p>예전엔 {@code Long sessionId} 하나였는데 (#187 안 (d))로 <b>소유권 비밀값</b>이 붙으면서
     * 둘이 됐다. 엔티티를 그대로 반환하지 않는 이유는 {@code open-in-view: false} 라 컨트롤러에서
     * lazy 접근이 터지기 때문이다 — 필요한 두 값만 트랜잭션 안에서 꺼내 담는다.
     *
     * @param sessionNonce {@code null} 이 아니다. 이 경로로 만들어진 세션은 항상 값을 갖는다
     *                     (NULL 인 것은 이 기능 배포 전에 시작된 세션뿐, V8 참조)
     * @param startTime <b>저장된 값</b>이다 (#467). 예전엔 이 필드가 없어서 컨트롤러가 응답을
     *                  만들며 {@code LocalDateTime.now()} 를 <b>새로 읽어</b> 실었고, 그러면
     *                  세션이 저장된 시각과 클라가 받는 시각이 다른 {@code now()} 호출이 되어
     *                  초 경계에서 1초 어긋났다(2026-08-23 실측: 응답 13:21:04 · DB 13:21:05).
     *                  <p>표시용 시각이 아니라서 아프다 — 이 값은 {@code pose_data} 의 멱등
     *                  앵커이자 파티션 키이고(#188 · #392), 리포트·재부착 조회가 <b>등호</b>로
     *                  찾는 바로 그 값이다. 「받은 시각 = 저장된 시각」이 성립해야 한다.
     * @param targetRepsPerSet 세션에 확정된 세트당 목표(추천 폴백 포함, V26). 앱이 «12회 x 3세트» 를 그리고
     *                         세트 cue 를 낼 근거다 — 세션 도중 바뀌지 않는다
     * @param targetSets 목표 세트 수. null = 열린 세트
     * @param syncGoodThreshold 싱크로율 정석 기준(V34) — AnalyzeRequest 로 AI 에 가는 것과 <b>같은 값</b>이다.
     *                          앱이 점수를 «정석/교정 필요/위험» 으로 칠하는 근거
     * @param syncWarnThreshold 싱크로율 위험 기준(V34). 이 점수 미만 = 위험
     */
    public record StartedSession(Long sessionId, String sessionNonce, LocalDateTime startTime, int aiWorkerIndex,
                                 Integer targetRepsPerSet, Integer targetSets,
                                 double syncGoodThreshold, double syncWarnThreshold) {}

    /**
     * [STEP 2: 운동 분석 시작 - Entry Point]
     * 앱의 요청을 받아 DB에 세션을 생성하고 즉시 세션 ID와 소유권 비밀값을 반환합니다. (응답 속도 최적화)
     *
     * <p><b>격리수준 READ COMMITTED (#1238).</b> {@code createSession} 의 활성 세션 확인은 잠그는 읽기다. 기본 REPEATABLE READ 에서는
     * 찾는 행이 없을 때 인덱스의 «빈 구간» 을 잠그는데, 여러 회원이 같은 구간을 함께 쥔 채 서로 INSERT 를 기다려 교착이 됐다
     * (2026-12-24, 신규 회원 15명 동시 시작 중 14건이 500). READ COMMITTED 는 빈 구간을 잠그지 않는다.
     * 같은 회원의 중복 시작은 회원 행 {@code FOR UPDATE} 와 그 뒤의 최신 읽기가 막으므로 달라지지 않는다.
     * 격리 수준은 가장 바깥 트랜잭션이 정한다 — 이 메서드를 다른 트랜잭션 안에서 부르면 적용되지 않는다.
     * 재현: {@code SessionStartDeadlockRaceTest}.
     *
     * <p>⚠️ Claude 선택(사용자 미확정, 2026-12-25): 1213 재시도 대신 이 방식을 고른 이유 — 동시에 시작하는 사람이 많을수록 재시도끼리
     * 또 부딪힌다. 좌표 저장(#276)도 같은 이유로 재시도보다 격리 수준을 먼저 고쳤다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public StartedSession startAnalysis(VideoRequestDto appDto, Long currentMemberId) {
        Member member = memberRepository.findById(currentMemberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));

        boolean countOnly = exercisesRepository.findByIdCached(appDto.getExerciseId())
                .map(ExerciseAnalysisCapabilities::isCountOnly).orElse(false);
        // 선호 영상(preferredUrl)은 더 이상 세션 시작의 조건이 아니다(#802). 예전에는 없으면 400(INVALID_INPUT_VALUE)이었는데, AI 는
        // AnalyzeRequest.reference_source 를 읽지 않고 기준 좌표는 DB(exercise_references)에서 온다 — 이 URL 은 세션 기록(관리자 목록)에
        // 남기는 용도뿐이다. 이미 값이 있는 회원은 그대로 기록하고, 없으면 빈 문자열이다(횟수만 재는 종목과 같다).
        String finalUrl = countOnly || member.getPreferredUrl() == null ? "" : member.getPreferredUrl();

        Session savedSession = sessionService.createSession(appDto, currentMemberId, finalUrl);
        // 만든 뒤에 본다 — 이미 진행 중인 운동이 있으면 «점검» 이 아니라 «진행 중(W005)» 으로 답해야 앱이 그 운동을 이어한다.
        if (maintenanceWindow.blocksNewSessions()) {
            throw new BusinessException(ErrorCode.MAINTENANCE);
        }
        Long sessionId = savedSession.getId();
        String persona = member.getSelectedPersona().name();
        // 저장된 엔티티에서 읽는다(persona와 동일한 이유) — appDto.getDepthMode()가 null이어도
        // createSession이 이미 FULL로 기본값을 채워 저장했으므로, 클라가 받는 값과 AI가 받는
        // 값이 어긋나지 않는다.
        String squatDepthMode = savedSession.getSquatDepthMode().name();
        // AI 로 갈 종목 코드·세트 목표는 nonce 와 같은 이유로 **여기서** 확정해 넘긴다 — 클라 응답(StartedSession)과
        // AnalyzeRequest 가 같은 엔티티의 같은 값을 보게. 비동기 워커에서 세션을 다시 읽으면 두 경로가 갈릴 수 있다.
        SessionTargets targets = SessionTargets.of(savedSession);

        // 커밋된 뒤에 보낸다. 커밋 전에 비동기 작업이 먼저 돌면, 서킷 OPEN·gRPC 에러 때 세션을 못 찾아 FAILED 로
        // 바꾸지 못하고 타임아웃(30분+)까지 방치된다.
        AnalysisStartCommand command = new AnalysisStartCommand(sessionId, appDto.getExerciseId(), finalUrl, persona,
                savedSession.getSessionNonce(), squatDepthMode, targets, appDto.getInputSource());
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        analysisRequestSender.send(command);
                    }
                }
        );

        // startTime 은 **저장된 엔티티에서** 꺼낸다 (#467). 여기서 now() 를 새로 읽으면
        // 클라가 받는 값이 DB 와 갈린다 — Session 의 @PrePersist 가 초 이하를 자르므로(#446)
        // 이 값은 이미 DB 에 박힌 것과 같은 값이다.
        return new StartedSession(sessionId, savedSession.getSessionNonce(),
                savedSession.getStartTime(),
                aiWorkers.workerFor(sessionId, savedSession.getAiInstanceEndpoint()),
                savedSession.getTargetRepsPerSet(), savedSession.getTargetSets(),
                // 판정 기준은 AnalyzeRequest 와 같은 targets 에서 꺼낸다 — 앱이 칠하는 기준과 AI 가 판정하는 기준이 한 값.
                targets.syncGoodThreshold(), targets.syncWarnThreshold());
    }
}
