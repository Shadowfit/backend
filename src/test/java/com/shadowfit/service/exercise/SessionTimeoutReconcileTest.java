package com.shadowfit.service.exercise;

import com.shadowfit.service.dispatch.OutboxPublisher;
import com.shadowfit.dto.report.detailreport.SessionReportResponseDto;
import com.shadowfit.service.exercise.callback.SessionCompletion;
import com.shadowfit.model.exercise.Category;
import com.shadowfit.model.exercise.Exercise;
import com.shadowfit.model.exercise.PoseData;
import com.shadowfit.model.exercise.Session;
import com.shadowfit.model.exercise.Status;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.SelectedPersona;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.model.outbox.OutboxEventType;
import com.shadowfit.model.report.Report;
import com.shadowfit.repository.exercise.CategoryRepository;
import com.shadowfit.repository.exercise.ExercisesRepository;
import com.shadowfit.repository.exercise.PoseDataRepository;
import com.shadowfit.repository.exercise.SessionRepository;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.repository.outbox.OutboxEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 타임아웃 리컨실리에이션 (이슈 #799) — AI 완료 콜백이 끝내 안 온 세션을 pose_data 만으로 완료시킨다.
 *
 * <p>지키는 것: ① 기록이 있으면 COMPLETED + «AI 없이 완료» 표시, 횟수·싱크·리포트가 pose_data 에서 나온다
 * ② 완료 시각이 스케줄러 시각이 아니라 마지막 활동 시각이다(유휴 시간이 운동 시간으로 안 부풀려진다)
 * ③ AI 에 중단 통보가 한 번만 간다 ④ 나중에 온 AI 콜백이 이 완료를 덮지 않는다 ⑤ 기록이 없으면 아무것도 안 바꾼다.
 */
@SpringBootTest
@Transactional
@DisplayName("타임아웃 리컨실리에이션 — pose_data 로 완료(#799)")
class SessionTimeoutReconcileTest {

    @Autowired private SessionCompletionTx sessionCompletionTx;
    @Autowired private SessionRepository sessionRepository;
    @Autowired private MemberRepository memberRepository;
    @Autowired private ExercisesRepository exercisesRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private PoseDataRepository poseDataRepository;
    @Autowired private OutboxEventRepository outboxEventRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    // 발행기가 테스트 도중 돌면 아웃박스 행 검증이 흔들린다 (SessionMeasurementStatusTest 와 같은 이유).
    @MockitoBean private OutboxPublisher outboxPublisher;

    private Member member;
    private Exercise exercise;

    @BeforeEach
    void setUp() {
        member = memberRepository.saveAndFlush(Member.builder()
                .email("reconcile@test.com").username("reconcile").password("dummy")
                .selectedPersona(SelectedPersona.BEGINNER).role(UserRole.USER).build());
        Category category = categoryRepository.save(Category.builder().name("LOWER").build());
        exercise = exercisesRepository.saveAndFlush(Exercise.builder()
                .name("스쿼트").category(category).expectedDurationMinutes(15)
                .analysisSupported(true).build());
    }

    private Session inProgress(LocalDateTime start, LocalDateTime lastActiveAt, LocalDateTime endTime) {
        return sessionRepository.saveAndFlush(Session.builder()
                .member(member).exercise(exercise)
                .startTime(start).lastActiveAt(lastActiveAt).endTime(endTime)
                .status(Status.IN_PROGRESS).build());
    }

    /** 인정 반복 하나 — 프레임 둘, 같은 싱크로율. created_at 을 세션 시작 시각으로 맞춘다(#392 앵커 등호 조회의 전제). */
    private void saveRep(Session session, int repNumber, double syncRate) {
        for (int i = 0; i < 2; i++) {
            poseDataRepository.save(PoseData.builder()
                    .session(session).repNumber(repNumber)
                    .timestampSec(repNumber * 10.0 + i).jointCoordinates("{}").syncRate(syncRate)
                    .build());
        }
        poseDataRepository.flush();
        jdbcTemplate.update("UPDATE pose_data SET created_at = ? WHERE session_id = ?",
                session.getStartTime(), session.getId());
    }

    private Session reload(Session session) {
        sessionRepository.flush();
        return sessionRepository.findById(session.getId()).orElseThrow();
    }

    private long stopRows(Session session) {
        return outboxEventRepository.findAll().stream()
                .filter(e -> e.getEventType() == OutboxEventType.STOP_ANALYSIS && session.getId().equals(e.getAggregateId()))
                .count();
    }

    @Test
    @DisplayName("기록이 있으면 COMPLETED — 횟수·싱크는 pose_data, «AI 없이 완료» 표시, 완료 시각은 마지막 활동, 리포트가 만들어진다")
    void completesFromPoseData() {
        LocalDateTime start = LocalDateTime.now().minusMinutes(40).truncatedTo(ChronoUnit.SECONDS);
        LocalDateTime lastActive = start.plusMinutes(8);
        Session session = inProgress(start, lastActive, null);
        saveRep(session, 1, 80.0);
        saveRep(session, 2, 90.0);

        boolean done = sessionCompletionTx.completeFromPoseDataIfStillInProgress(session.getId(), LocalDateTime.now(), "timeout-pose-data");

        assertThat(done).isTrue();
        Session after = reload(session);
        assertThat(after.getStatus()).isEqualTo(Status.COMPLETED);
        assertThat(after.isCompletedWithoutAi()).isTrue();
        assertThat(after.getTotalReps()).isEqualTo(2);
        assertThat(after.getAvgSyncRate()).isEqualByComparingTo(new BigDecimal("85"));
        assertThat(after.getMaxSyncRate()).isEqualByComparingTo(new BigDecimal("90"));
        assertThat(after.getMinSyncRate()).isEqualByComparingTo(new BigDecimal("80"));
        assertThat(after.getMeasurementStatus()).isNull();
        assertThat(after.getEndTime()).as("유휴 대기 시간이 운동 시간에 안 들어간다").isEqualTo(lastActive);

        Integer reports = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM session_reports WHERE session_id = ?", Integer.class, session.getId());
        assertThat(reports).as("리포트 선계산").isEqualTo(1);
        assertThat(stopRows(session)).as("AI 메모리의 세션 상태를 지우는 통보").isEqualTo(1);

        assertThat(SessionReportResponseDto.of(after, Report.of(after, null)).isCompletedWithoutAi()).isTrue();
    }

    @Test
    @DisplayName("뒤늦게 온 AI 콜백은 이 완료를 덮지 않는다 — 멱등 가드")
    void laterAiCallbackIsIgnored() {
        LocalDateTime start = LocalDateTime.now().minusMinutes(40).truncatedTo(ChronoUnit.SECONDS);
        Session session = inProgress(start, start.plusMinutes(8), null);
        saveRep(session, 1, 80.0);
        sessionCompletionTx.completeFromPoseDataIfStillInProgress(session.getId(), LocalDateTime.now(), "timeout-pose-data");

        sessionCompletionTx.applyComplete(SessionCompletion.builder()
                .sessionId(session.getId()).totalReps(5).build());

        Session after = reload(session);
        assertThat(after.getTotalReps()).isEqualTo(1);
        assertThat(after.isCompletedWithoutAi()).isTrue();
    }

    @Test
    @DisplayName("사용자가 종료를 눌렀던 세션 — 완료 시각은 그 종료 시각, 통보는 다시 넣지 않는다(종료 때 이미 적재)")
    void userEndedSession_keepsEndTimeAndDoesNotRenotify() {
        LocalDateTime start = LocalDateTime.now().minusMinutes(40).truncatedTo(ChronoUnit.SECONDS);
        LocalDateTime ended = start.plusMinutes(6);
        Session session = inProgress(start, start.plusMinutes(5), ended);
        saveRep(session, 1, 70.0);

        assertThat(sessionCompletionTx.completeFromPoseDataIfStillInProgress(session.getId(), LocalDateTime.now(), "timeout-pose-data")).isTrue();

        Session after = reload(session);
        assertThat(after.getEndTime()).isEqualTo(ended);
        assertThat(stopRows(session)).isZero();
    }

    @Test
    @DisplayName("기록이 없으면 아무것도 안 바꾼다 — 스케줄러가 예전대로 FAILED 로 걷는다")
    void noPoseData_leavesSessionAlone() {
        Session session = inProgress(LocalDateTime.now().minusMinutes(40), null, null);

        boolean done = sessionCompletionTx.completeFromPoseDataIfStillInProgress(session.getId(), LocalDateTime.now(), "timeout-pose-data");

        assertThat(done).isFalse();
        Session after = reload(session);
        assertThat(after.getStatus()).isEqualTo(Status.IN_PROGRESS);
        assertThat(after.isCompletedWithoutAi()).isFalse();
        assertThat(stopRows(session)).isZero();
    }

    @Test
    @DisplayName("이미 끝난 세션(FAILED·COMPLETED)은 건드리지 않는다")
    void notInProgress_isNoop() {
        Session session = inProgress(LocalDateTime.now().minusMinutes(40), null, null);
        saveRep(session, 1, 80.0);
        Session failed = sessionRepository.findById(session.getId()).orElseThrow();
        failed.fail(LocalDateTime.now());
        sessionRepository.saveAndFlush(failed);

        assertThat(sessionCompletionTx.completeFromPoseDataIfStillInProgress(session.getId(), LocalDateTime.now(), "timeout-pose-data")).isFalse();
        assertThat(reload(session).getStatus()).isEqualTo(Status.FAILED);
    }
}
