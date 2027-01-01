package com.shadowfit.integration;

import com.shadowfit.dto.goal.GoalCreateRequestDto;
import com.shadowfit.dto.group.CreateGroupRequestDto;
import com.shadowfit.dto.moderation.ReportRequestDto;
import com.shadowfit.service.exercise.callback.PoseFrame;
import com.shadowfit.service.exercise.callback.SessionCompletion;
import com.shadowfit.model.exercise.*;
import com.shadowfit.model.goal.GoalType;
import com.shadowfit.model.group.*;
import com.shadowfit.model.member.*;
import com.shadowfit.model.moderation.ReportReason;
import com.shadowfit.model.moderation.ReportTargetType;
import com.shadowfit.repository.exercise.*;
import com.shadowfit.repository.group.*;
import com.shadowfit.repository.member.*;
import com.shadowfit.repository.report.ReportRepository;
import com.shadowfit.service.exercise.*;
import com.shadowfit.service.goal.GoalService;
import com.shadowfit.service.group.*;
import com.shadowfit.service.member.*;
import com.shadowfit.service.moderation.ContentReportService;
import com.shadowfit.service.recommendation.RecommendationService;
import com.shadowfit.service.report.ReportService;
import com.shadowfit.support.MySqlContainerSupport;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;

/**
 * 동시 요청·프록시·실제 SQL 이 있어야 드러나는 버그의 회귀 테스트 — 실제 MySQL, 클래스 단위 {@code @Transactional} 없음
 * (이유는 {@link SessionAndGroupIntegrityRaceTest}).
 */
@SpringBootTest(properties = {"scheduling.enabled=false", "spring.grpc.server.enabled=false"})
@ActiveProfiles("race")
class DoubleTapAndHistoryRaceTest extends MySqlContainerSupport {

    @Autowired MemberService memberService;
    @Autowired MemberRepository memberRepository;
    @Autowired PasswordEncoder encoder;
    @Autowired ErasureReplayService erasureReplayService;
    @Autowired GroupService groupService;
    @Autowired GroupEventService groupEventService;
    @Autowired GroupRepository groupRepository;
    @Autowired GroupFeedService groupFeedService;
    @Autowired MemberBlockService blockService;
    @Autowired ContentReportService reportContent;
    @Autowired GoalService goalService;
    @Autowired ReportService reportService;
    @Autowired ReportRepository reportRepository;
    @Autowired RecommendationService recommendation;
    @Autowired SessionRepository sessions;
    @Autowired ExercisesRepository exercises;
    @Autowired SessionCompletionTx completionTx;
    @Autowired PoseDataService poseDataService;
    @Autowired JdbcTemplate jdbc;
    @Autowired com.shadowfit.service.verdict.VerdictReportService verdictReports;
    @Autowired PlatformTransactionManager tm;

    static final AtomicInteger N = new AtomicInteger();

    Member member() {
        String u = "bh" + N.incrementAndGet() + "x" + System.nanoTime() % 1_000_000;
        return memberRepository.saveAndFlush(Member.builder().email(u + "@test.com").username(u)
                .password(encoder.encode("password123")).selectedPersona(SelectedPersona.BEGINNER)
                .workoutLevel(WorkoutLevel.INTERMEDIATE).role(UserRole.USER).build());
    }
    Long group(Member owner, Member... others) {
        Long id = groupService.createGroup(owner.getId(), new CreateGroupRequestDto("모임")).getId();
        for (Member m : others) new TransactionTemplate(tm).executeWithoutResult(s ->
                groupService.admit(groupRepository.findByIdForUpdate(id).orElseThrow(), memberRepository.findById(m.getId()).orElseThrow()));
        return id;
    }
    Exercise squat() {
        return exercises.findAll().stream().filter(e -> "SQUAT".equals(e.getCode())).findFirst().orElseThrow();
    }
    Session session(Member m, LocalDateTime start, Status st, BigDecimal avg) {
        return sessions.saveAndFlush(Session.builder().targetRepsPerSet(10).member(m).exercise(squat()).startTime(start)
                .endTime(st == Status.COMPLETED ? start.plusMinutes(10) : null).status(st).totalReps(avg == null ? 0 : 10)
                .avgSyncRate(avg).maxSyncRate(avg).minSyncRate(avg).build());
    }
    PoseFrame rep(int n, double t) {
        return PoseFrame.builder().repNumber(n).timestampSec(t).syncRate(85)
                .jointCoordinates("[]").smoothedKneeAngle(80).build();
    }
    /** 같은 일을 두 스레드가 동시에 — 난 예외들을 모은다. */
    List<Throwable> twice(Runnable r) throws Exception {
        List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());
        CyclicBarrier b = new CyclicBarrier(2);
        List<Thread> ts = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            Thread t = new Thread(() -> { try { b.await(); r.run(); } catch (Throwable e) { errors.add(e); } });
            t.start(); ts.add(t);
        }
        for (Thread t : ts) t.join();
        return errors;
    }

    @Test void daily는_지난_파기기록을_지워야한다() {
        jdbc.update("INSERT INTO member_erasures (member_id, member_created_at, erased_at) VALUES (9900001, NULL, ?)",
                LocalDateTime.now().minusDays(41));
        Throwable t = catchThrowable(() -> erasureReplayService.daily());
        assertThat(t).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM member_erasures WHERE member_id=9900001", Integer.class)).isZero();
    }

    @Test void 옛_리포트는_나중_운동과_비교하면_안된다() {
        Member m = member();
        LocalDateTime now = LocalDateTime.now();
        Session old = session(m, now.minusDays(3), Status.COMPLETED, new BigDecimal("60"));
        session(m, now.minusDays(1), Status.COMPLETED, new BigDecimal("90"));
        jdbc.update("INSERT INTO session_reports (member_id, session_id, created_at, updated_at) VALUES (?,?,NOW(),NOW())", m.getId(), old.getId());
        var dto = reportService.getSessionReport(old.getId(), m.getId());
        assertThat(dto.getComparisonWithPrevious()).as("가장 오래된 세션이라 이전 세션이 없다").isNull();
    }

    @Test void 차단_더블탭() throws Exception {
        List<Throwable> all = new ArrayList<>();
        for (int i = 0; i < 10; i++) { Member a = member(), b = member(); all.addAll(twice(() -> blockService.block(a.getId(), b.getId()))); }
        assertThat(all).as("10번 중 실패 " + all.size()).isEmpty();
    }

    @Test void 판정_신고_더블탭() throws Exception {
        List<Throwable> all = new ArrayList<>();
        Member m = member();
        var request = new com.shadowfit.dto.verdict.VerdictReportRequestDto(true, 1, com.shadowfit.model.verdict.VerdictReason.NOT_A_REP);
        for (int i = 0; i < 10; i++) {
            Long id = session(m, LocalDateTime.now().minusDays(i + 1), Status.COMPLETED, new BigDecimal("80")).getId();
            jdbc.update("INSERT INTO session_reports (member_id, session_id, detailed_analysis, created_at, updated_at) VALUES (?,?,?,NOW(),NOW())",
                    m.getId(), id, "{\"repTrend\":[{\"repNumber\":1,\"syncRate\":80.0,\"timeStamp\":\"00:05\",\"counted\":true}]}");
            all.addAll(twice(() -> verdictReports.report(m.getId(), id, request)));
            assertThat(verdictReports.mine(m.getId(), id)).hasSize(1);
        }
        assertThat(all).as("10번 중 실패 " + all.size()).isEmpty();
    }

    @Test void 신고_더블탭() throws Exception {
        List<Throwable> all = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            Member a = member(), b = member();
            Long g = group(b, a);
            Long ev = groupEventService.publish(g, b.getId(), GroupEventTypes.SESSION_SHARED, "{}").getId();
            all.addAll(twice(() -> reportContent.report(a.getId(), new ReportRequestDto(ReportTargetType.FEED_POST, ev, ReportReason.values()[0], null))));
        }
        assertThat(all).as("10번 중 실패 " + all.size()).isEmpty();
    }

    @Test void 응원_더블탭() throws Exception {
        List<Throwable> all = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            Member a = member(), b = member();
            Long g = group(b, a);
            Long seq = groupEventService.publish(g, b.getId(), GroupEventTypes.SESSION_SHARED, "{}").getSeq();
            all.addAll(twice(() -> groupFeedService.cheer(g, seq, a.getId(), "화이팅")));
        }
        assertThat(all).as("10번 중 실패 " + all.size()).isEmpty();
    }

    @Test void 목표_더블탭은_중복오류로_답해야한다() throws Exception {
        List<Throwable> all = new ArrayList<>();
        for (int i = 0; i < 10; i++) { Member a = member(); all.addAll(twice(() -> goalService.createGoal(a.getId(), new GoalCreateRequestDto(GoalType.WEEKLY_SESSIONS, 3)))); }
        assertThat(all).allMatch(e -> e instanceof com.shadowfit.global.error.BusinessException);
    }

    @Test void 한시간_넘은_운동의_회차도_저장돼야한다() {
        Member m = member();
        Session s = session(m, LocalDateTime.now().minusMinutes(61), Status.IN_PROGRESS, null);
        assertThat(catchThrowable(() -> poseDataService.savePoseDataBatch(s.getId(), List.of(rep(200, 3605))))).isNull();
    }

    @Test void 늦은_완료보고가_종료시각을_바꾸면_안된다() {
        Member m = member();
        Session s = session(m, LocalDateTime.now().minusMinutes(30), Status.IN_PROGRESS, null);
        poseDataService.savePoseDataBatch(s.getId(), List.of(rep(1, 10), rep(1, 11)));
        LocalDateTime pressed = LocalDateTime.now().minusMinutes(9).withNano(0);
        jdbc.update("UPDATE exercise_sessions SET end_time=? WHERE id=?", pressed, s.getId());
        completionTx.applyComplete(SessionCompletion.builder().sessionId(s.getId()).totalReps(1).build());
        assertThat(sessions.findById(s.getId()).orElseThrow().getEndTime()).isEqualTo(pressed);
    }

    @Test void 측정안된_세션은_추천평균에서_빠져야한다() {
        Member m = member();
        LocalDateTime now = LocalDateTime.now();
        session(m, now.minusDays(2), Status.COMPLETED, new BigDecimal("90"));
        session(m, now.minusDays(1), Status.COMPLETED, null);
        assertThat(recommendation.getNextSessionRecommendation(m.getId(), squat().getId()).toString()).contains("90.0%");
    }
}
