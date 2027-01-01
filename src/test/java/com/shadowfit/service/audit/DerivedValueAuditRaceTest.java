package com.shadowfit.service.audit;

import com.shadowfit.dto.admin.DailyLogFixRequestDto.DailyLogKey;
import com.shadowfit.dto.admin.DerivedValueDiffDto;
import com.shadowfit.dto.admin.DerivedValueDiffDto.DerivedValueField;
import com.shadowfit.dto.admin.DerivedValueFixResultDto;
import com.shadowfit.dto.admin.SessionValueAuditDto;
import com.shadowfit.global.observability.DataRuleMonitor;
import com.shadowfit.model.exercise.Category;
import com.shadowfit.model.exercise.Exercise;
import com.shadowfit.model.exercise.Session;
import com.shadowfit.model.exercise.Status;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.SelectedPersona;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.repository.exercise.CategoryRepository;
import com.shadowfit.repository.exercise.ExercisesRepository;
import com.shadowfit.repository.exercise.SessionRepository;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.service.exercise.SessionCompletionTx;
import com.shadowfit.support.MySqlContainerSupport;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 저장된 합계값에 일부러 어긋남을 넣고, 모두 찾는지·고치는지·두 번 돌려도 같은지 본다 (#1410).
 * 정상 데이터는 손으로 만들지 않고 실제 완료 처리({@link SessionCompletionTx})로 만든다 — 식이 달라지면 여기서 드러난다.
 */
@SpringBootTest(properties = {"scheduling.enabled=false"})
@ActiveProfiles("race")
@DisplayName("저장된 합계값 대조와 재계산 (실 MySQL)")
class DerivedValueAuditRaceTest extends MySqlContainerSupport {

    private static final String ADMIN = "audit-admin@test.local";

    @Autowired private DerivedValueAuditService audit;
    @Autowired private DerivedValueMonitor monitor;
    @Autowired private SessionCompletionTx completionTx;
    @Autowired private MemberRepository memberRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private ExercisesRepository exercisesRepository;
    @Autowired private SessionRepository sessionRepository;
    @Autowired private MeterRegistry registry;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private Clock clock;

    private Member member;
    private Exercise exercise;
    private Category category;
    private LocalDate today;
    private final List<Long> sessionIds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        today = LocalDate.now(clock);
        member = memberRepository.saveAndFlush(Member.builder()
                .email("audit-race@test.local").username("audit-race").password("x").weight(70.0)
                .selectedPersona(SelectedPersona.BEGINNER).role(UserRole.USER).build());
        category = categoryRepository.saveAndFlush(Category.builder().name("AUDIT_RACE").build());
        exercise = exercisesRepository.saveAndFlush(Exercise.builder()
                .name("audit-race-squat").category(category).expectedDurationMinutes(15).build());
    }

    @AfterEach
    void tearDown() {
        sessionIds.forEach(id -> jdbc.update("DELETE FROM pose_data WHERE session_id = ?", id));
        jdbc.update("DELETE FROM exercise_sessions WHERE member_id = ?", member.getId());
        jdbc.update("DELETE FROM users WHERE id = ?", member.getId());
        jdbc.update("DELETE FROM exercises WHERE id = ?", exercise.getId());
        jdbc.update("DELETE FROM categories WHERE id = ?", category.getId());
    }

    /** 어제 {@code hour} 시에 시작해 10분 59초 운동한 세션을 실제 완료 처리로 끝낸다. 5회씩 2세트, 회차마다 프레임 수가 다르다. */
    private Long completed(int hour) {
        Long id = recorded(hour);
        complete(id);
        return id;
    }

    private void complete(Long id) {
        assertThat(completionTx.completeFromPoseDataIfStillInProgress(id, LocalDateTime.now(clock), "test")).isTrue();
    }

    /** 좌표까지 저장되고 완료만 남은 세션. */
    private Long recorded(int hour) {
        LocalDateTime start = today.minusDays(1).atTime(hour, 0);
        Session s = sessionRepository.saveAndFlush(Session.builder()
                .member(member).exercise(exercise).startTime(start).endTime(start.plusMinutes(10).plusSeconds(59))
                .status(Status.IN_PROGRESS).difficultyLevel(1).targetRepsPerSet(5).build());
        sessionIds.add(s.getId());
        for (int rep = 1; rep <= 10; rep++) {
            for (int f = 0; f <= rep % 3; f++) {
                pose(s, rep, rep * 3 + f * 0.2, 70 + rep * 1.37);
            }
        }
        jdbc.update("INSERT INTO exercise_rejected_attempts (session_id, attempt_no, reason, sync_rate, torso_tilt_deg, timestamp_sec, created_at) "
                + "VALUES (?, 1, 'DEPTH_NOT_CONFIRMED', 41.33, 0, 40, ?)", s.getId(), start);
        return s.getId();
    }

    private void pose(Session s, int rep, double sec, double sync) {
        jdbc.update("INSERT INTO pose_data (session_id, rep_number, timestamp_sec, joint_coordinates, sync_rate, created_at) "
                + "VALUES (?, ?, ?, '{}', ?, ?)", s.getId(), rep, sec, sync, s.getStartTime());
    }

    private List<DerivedValueDiffDto> sessionDiffs() {
        List<DerivedValueDiffDto> all = new ArrayList<>();
        Long after = 0L;
        while (after != null) {
            SessionValueAuditDto page = audit.auditSessions(after, 2); // 작게 나눠 이어 보기까지 함께 본다
            all.addAll(page.diffs());
            after = page.nextAfterId();
        }
        return all.stream().filter(d -> d.memberId().equals(member.getId())).toList();
    }

    private List<DerivedValueDiffDto> dailyDiffs() {
        return audit.auditDailyLogs(today.minusDays(7), today).diffs().stream().filter(d -> d.memberId().equals(member.getId())).toList();
    }

    private List<Map<String, Object>> changes() {
        return jdbc.queryForList("SELECT * FROM derived_value_changes WHERE member_id = ? ORDER BY id", member.getId());
    }

    private String snapshot() {
        return jdbc.queryForList("SELECT id, total_reps, avg_sync_rate, max_sync_rate, min_sync_rate, calories_burned, version FROM exercise_sessions WHERE member_id = ? ORDER BY id", member.getId())
                + " " + jdbc.queryForList("SELECT ss.* FROM exercise_session_sets ss JOIN exercise_sessions s ON s.id = ss.session_id WHERE s.member_id = ? ORDER BY 1, 2", member.getId())
                + " " + jdbc.queryForList("SELECT log_date, memo, total_exercise_time, total_calories FROM daily_logs WHERE member_id = ? ORDER BY 1", member.getId())
                + " " + changes();
    }

    @Test
    @DisplayName("실제 완료 처리로 만든 값은 하나도 어긋나지 않는다")
    void normalDataIsClean() {
        completed(9);
        completed(10);
        assertThat(sessionDiffs()).isEmpty();
        assertThat(dailyDiffs()).isEmpty();
    }

    @Test
    @DisplayName("넣은 어긋남을 모두 찾고, 고치면 처음 값으로 돌아오며, 두 번 돌려도 같다")
    void findsAndFixesEverything() {
        List<Long> ids = new ArrayList<>();
        for (int h = 8; h < 14; h++) {
            ids.add(completed(h));
        }
        String values = snapshot().replaceAll("version=\\d+", "");
        LocalDate day = today.minusDays(1);

        jdbc.update("UPDATE exercise_sessions SET avg_sync_rate = avg_sync_rate + 0.01 WHERE id = ?", ids.get(0));      // 가장 작은 차이
        jdbc.update("UPDATE exercise_sessions SET max_sync_rate = NULL WHERE id = ?", ids.get(1));
        jdbc.update("UPDATE exercise_session_sets SET reps = 4 WHERE session_id = ? AND set_no = 2", ids.get(2));
        jdbc.update("DELETE FROM exercise_session_sets WHERE session_id = ? AND set_no = 1", ids.get(3));
        jdbc.update("INSERT INTO exercise_session_sets (session_id, set_no, reps, avg_sync_rate, started_sec, ended_sec) VALUES (?, 3, 1, 90, 1, 2)", ids.get(4));
        jdbc.update("UPDATE daily_logs SET total_exercise_time = total_exercise_time + 10, total_calories = total_calories + 1 WHERE member_id = ?", member.getId());

        assertThat(sessionDiffs()).extracting(DerivedValueDiffDto::sessionId).containsExactlyElementsOf(ids.subList(0, 5));
        assertThat(sessionDiffs()).flatExtracting(DerivedValueDiffDto::fields).extracting(DerivedValueField::name)
                .containsExactly("avg_sync_rate", "max_sync_rate", "set_2", "set_1", "set_3");
        assertThat(dailyDiffs()).singleElement().satisfies(d -> {
            assertThat(d.logDate()).isEqualTo(day);
            assertThat(d.fields()).extracting(DerivedValueField::name).containsExactly("total_exercise_time", "total_calories");
            assertThat(d.fields().getFirst()).isEqualTo(new DerivedValueField("total_exercise_time", "70", "60"));
        });
        assertThat(changes()).as("보기만 해서는 아무것도 안 바뀐다").isEmpty();

        // 절반만 고치고 멈춘 뒤 전부 다시 실행한다
        assertThat(audit.fixSessions(ids.subList(0, 2), ADMIN)).isEqualTo(new DerivedValueFixResultDto(2, 0, 0));
        assertThat(audit.fixSessions(ids, ADMIN)).isEqualTo(new DerivedValueFixResultDto(3, 3, 0));
        assertThat(audit.fixDailyLogs(List.of(new DailyLogKey(member.getId(), day)), ADMIN)).isEqualTo(new DerivedValueFixResultDto(1, 0, 0));

        assertThat(sessionDiffs()).isEmpty();
        assertThat(dailyDiffs()).isEmpty();
        assertThat(changes()).hasSize(7).allSatisfy(c -> assertThat(c.get("changed_by")).isEqualTo(ADMIN));
        assertThat(changes()).filteredOn(c -> c.get("field").equals("total_calories")).singleElement()
                .satisfies(c -> assertThat(c.get("before_value")).as("칼로리 숫자는 남기지 않는다").isNull());
        String after = snapshot();
        assertThat(after.replaceAll("version=\\d+", "").replace(changes().toString(), "[]")).isEqualTo(values);

        assertThat(audit.fixSessions(ids, ADMIN)).isEqualTo(new DerivedValueFixResultDto(0, 6, 0));
        assertThat(audit.fixDailyLogs(List.of(new DailyLogKey(member.getId(), day)), ADMIN)).isEqualTo(new DerivedValueFixResultDto(0, 1, 0));
        assertThat(snapshot()).as("두 번째 실행은 기록까지 그대로").isEqualTo(after);
    }

    @Test
    @DisplayName("일지 행이 없는 날도 찾아 만들고, 메모는 건드리지 않는다. 세션이 없는 날의 합계는 0 으로")
    void missingAndLeftoverDailyLog() {
        completed(9);
        LocalDate day = today.minusDays(1);
        jdbc.update("DELETE FROM daily_logs WHERE member_id = ?", member.getId());
        jdbc.update("INSERT INTO daily_logs (member_id, log_date, memo, total_exercise_time, total_calories) VALUES (?, ?, '메모', 30, 5)", member.getId(), day.minusDays(1));
        jdbc.update("INSERT INTO daily_logs (member_id, log_date, memo, total_exercise_time, total_calories) VALUES (?, ?, '운동 안 함', NULL, NULL)", member.getId(), day.minusDays(2));

        assertThat(dailyDiffs()).extracting(DerivedValueDiffDto::logDate).containsExactly(day.minusDays(1), day);
        audit.fixDailyLogs(List.of(new DailyLogKey(member.getId(), day), new DailyLogKey(member.getId(), day.minusDays(1))), ADMIN);
        assertThat(dailyDiffs()).isEmpty();
        assertThat(jdbc.queryForMap("SELECT memo, total_exercise_time FROM daily_logs WHERE member_id = ? AND log_date = ?", member.getId(), day.minusDays(1)))
                .containsEntry("memo", "메모").containsEntry("total_exercise_time", 0);
    }

    @Test
    @DisplayName("원본이 없거나 줄어든 세션은 «대조 못 함» 으로 세고 고치지 않는다")
    void missingRawIsNotTouched() {
        Long gone = completed(9);
        Long shrunk = completed(10);
        Long old = completed(11);
        jdbc.update("DELETE FROM pose_data WHERE session_id = ?", gone);
        jdbc.update("DELETE FROM pose_data WHERE session_id = ? AND rep_number > 7", shrunk);
        jdbc.update("UPDATE exercise_sessions SET avg_sync_rate = 1 WHERE member_id = ?", member.getId());
        LocalDateTime longAgo = today.minusMonths(3).atTime(9, 0);
        jdbc.update("UPDATE exercise_sessions SET start_time = ?, end_time = ? WHERE id = ?", longAgo, longAgo.plusMinutes(5), old);

        assertThat(sessionDiffs()).isEmpty();
        assertThat(audit.auditSessions(gone - 1, 100).uncheckable()).isEqualTo(2);
        assertThat(audit.fixSessions(List.of(gone, shrunk, old, -1L), ADMIN)).isEqualTo(new DerivedValueFixResultDto(0, 4, 0));
        assertThat(jdbc.queryForList("SELECT avg_sync_rate FROM exercise_sessions WHERE member_id = ?", BigDecimal.class, member.getId()))
                .allSatisfy(v -> assertThat(v).isEqualByComparingTo("1"));
    }

    @Test
    @DisplayName("일지를 다시 세는 동안 세션이 완료돼도 그 몫이 사라지거나 두 번 들어가지 않는다")
    void concurrentCompletion() {
        LocalDate day = today.minusDays(1);
        completed(0);
        for (int h = 1; h <= 8; h++) {
            Long id = recorded(h);
            jdbc.update("UPDATE daily_logs SET total_exercise_time = 999 WHERE member_id = ?", member.getId());
            CyclicBarrier start = new CyclicBarrier(2);
            CompletableFuture<Void> fix = CompletableFuture.runAsync(() -> {
                await(start);
                assertThat(audit.fixDailyLogs(List.of(new DailyLogKey(member.getId(), day)), ADMIN).failed()).isZero();
            });
            await(start);
            complete(id);
            fix.join();
            assertThat(dailyDiffs()).isEmpty();
            assertThat(jdbc.queryForObject("SELECT total_exercise_time FROM daily_logs WHERE member_id = ?", Integer.class, member.getId()))
                    .isEqualTo((h + 1) * 10);
        }
    }

    private static void await(CyclicBarrier barrier) {
        try {
            barrier.await();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("밤 점검은 세기만 한다 — 게이지가 알람 지표로 나가고 값은 그대로다")
    void monitorOnlyCounts() {
        Long id = completed(9);
        // DB 를 다른 시험과 함께 쓴다 — 남이 남긴 행이 있을 수 있어 전체 건수가 아니라 늘어난 수를 본다.
        refreshNow();
        double sessionsBefore = gauge(DerivedValueMonitor.SESSION_RULE);
        double dailyBefore = gauge(DerivedValueMonitor.DAILY_RULE);
        jdbc.update("UPDATE exercise_sessions SET avg_sync_rate = 1 WHERE id = ?", id);
        jdbc.update("UPDATE daily_logs SET total_exercise_time = 1 WHERE member_id = ?", member.getId());
        String before = snapshot();
        refreshNow();
        assertThat(gauge(DerivedValueMonitor.SESSION_RULE) - sessionsBefore).isEqualTo(1);
        assertThat(gauge(DerivedValueMonitor.DAILY_RULE) - dailyBefore).isEqualTo(1);
        assertThat(snapshot()).isEqualTo(before);
    }

    /** 방금 돈 작업의 잠금(최소 1분)이 남아 있으면 건너뛰므로 먼저 푼다. */
    private void refreshNow() {
        jdbc.update("UPDATE shedlock SET lock_until = NOW(3) - INTERVAL 1 HOUR WHERE name = 'derivedValueMonitor'");
        monitor.refresh();
    }

    private double gauge(String rule) {
        return registry.get(DataRuleMonitor.METRIC).tag("rule", rule).gauge().value();
    }
}
