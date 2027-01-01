package com.shadowfit.integration;

import com.shadowfit.dto.exercises.VideoRequestDto;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.model.exercise.Category;
import com.shadowfit.model.exercise.Exercise;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.SelectedPersona;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.repository.exercise.CategoryRepository;
import com.shadowfit.repository.exercise.ExercisesRepository;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.service.exercise.SessionService;
import com.shadowfit.service.exercise.SessionTimeoutScheduler;
import com.shadowfit.service.exercise.callback.SessionCompletion;
import com.shadowfit.service.group.GroupService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.AopTestUtils;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 시작·종료·AI 완료·시간 초과·삭제가 아무 순서로, 중복돼, 늦게 와도 지켜야 할 규칙을 본다(#1463).
 *
 * <p>순서는 씨앗값으로 만든다. 실패하면 동작을 하나씩 빼 가장 짧은 순서로 줄여 씨앗값과 함께 알려 준다.
 * 순서 수는 환경 변수 {@code SESSION_SEQUENCES} 로 늘리고(기본 {@value #DEFAULT_SEQUENCES}), 첫 씨앗값은
 * {@code SESSION_SEQUENCE_START} 로 옮긴다(기본 0). 매일 긴 판(session-sequences-daily.yml)이 날마다 다른 구간을 돌린다.
 *
 * <p>한 번에 하나씩 부른다. 동시 실행(잠금·낙관적 락)은 실제 MySQL 시험이 본다.
 */
@SpringBootTest
@TestPropertySource(properties = {"scheduling.enabled=false", "spring.grpc.server.enabled=false"})
@DisplayName("세션 요청이 뒤섞여 와도 규칙이 지켜진다")
class SessionSequenceInvariantTest {

    static final int DEFAULT_SEQUENCES = 100;
    private static final int STEPS = 14;

    static final class MutableClock extends Clock {
        private volatile Instant now = Instant.parse("2026-06-01T03:00:00Z");

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("Asia/Seoul");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    @TestConfiguration
    static class ClockOverride {
        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock();
        }
    }

    private enum Action { START, SAVE_REP, END, AI_COMPLETE, REATTACH_CHECK, DELETE, SHORT_WAIT, LONG_WAIT, TIMEOUT_SWEEP }

    /** {@code target} 은 지금까지 만든 세션 중 몇 번째 전 것인가. 0 이 가장 최근이라, 늦게 온 요청은 1 이상이다. */
    private record Step(Action action, int target, int value) {
        @Override
        public String toString() {
            return action + "(" + target + "," + value + ")";
        }
    }

    private record Row(String status, LocalDateTime endTime, int totalReps) { }

    @Autowired private SessionService sessionService;
    @Autowired private SessionTimeoutScheduler timeoutScheduler;
    @Autowired private GroupService groupService;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private MutableClock clock;
    @Autowired private MemberRepository memberRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private ExercisesRepository exercisesRepository;

    private Member member;
    private Exercise squat;
    private final Set<String> coveredTransitions = new TreeSet<>();

    @BeforeEach
    void setUp() {
        cleanAll();
        member = memberRepository.saveAndFlush(Member.builder()
                .email("sequence-1463@test.com").username("seq").password("dummy")
                .selectedPersona(SelectedPersona.BEGINNER).role(UserRole.USER).build());
        Category category = categoryRepository.saveAndFlush(Category.builder().name("LOWER").build());
        squat = exercisesRepository.saveAndFlush(Exercise.builder()
                .name("스쿼트").category(category).expectedDurationMinutes(15).analysisSupported(true).build());
        // 모임이 있어야 완료 때 피드 이벤트가 적재된다 — «한 번만» 을 볼 대상이다.
        groupService.createGroup(member.getId(), new com.shadowfit.dto.group.CreateGroupRequestDto("순서"));
    }

    @AfterEach
    void cleanAll() {
        for (String table : List.of("outbox_events", "pose_data", "exercise_session_sets", "session_feedback_logs", "session_report_poses", "session_reports",
                "daily_logs", "group_events", "group_members", "workout_groups", "exercise_sessions")) {
            jdbcTemplate.execute("DELETE FROM " + table);
        }
        jdbcTemplate.update("DELETE FROM users WHERE email = 'sequence-1463@test.com'");
        jdbcTemplate.update("DELETE FROM exercises WHERE name = '스쿼트'");
        jdbcTemplate.update("DELETE FROM categories WHERE name = 'LOWER'");
    }

    @Test
    @DisplayName("무작위 순서 — 끝난 세션은 되돌아가지 않고, 완료 알림은 한 번이고, 일지는 세션과 맞는다")
    void randomSequences_keepInvariants() {
        int sequences = Integer.parseInt(System.getenv().getOrDefault("SESSION_SEQUENCES", "" + DEFAULT_SEQUENCES));
        int start = Integer.parseInt(System.getenv().getOrDefault("SESSION_SEQUENCE_START", "0"));
        for (int seed = start; seed < start + sequences; seed++) {
            List<Step> steps = generate(new Random(seed));
            String violation = run(steps);
            if (violation != null) {
                List<Step> shortest = shrink(steps);
                throw new AssertionError("seed=" + seed + " — " + run(shortest) + "\n줄인 순서: " + shortest);
            }
        }
        // 순서가 한쪽으로 치우치면 통과해도 본 것이 없다 — 핵심 이동이 실제로 일어났는지 확인한다.
        assertThat(coveredTransitions).contains(
                "AI_COMPLETE:IN_PROGRESS→COMPLETED", "AI_COMPLETE:FAILED→COMPLETED",
                "TIMEOUT_SWEEP:IN_PROGRESS→COMPLETED", "TIMEOUT_SWEEP:IN_PROGRESS→FAILED");
        System.out.println("순서 " + sequences + "개(씨앗값 " + start + "부터), 덮은 상태 이동: " + coveredTransitions);
    }

    @Test
    @DisplayName("종료를 누른 세션이 시간 초과로 걷혀도 AI 중단 통보는 한 번이다 (#98 가드를 빼면 실패하는 가장 짧은 순서)")
    void endThenTimeout_notifiesAiOnce() {
        assertThat(run(List.of(new Step(Action.START, 0, 0), new Step(Action.END, 0, 0),
                new Step(Action.LONG_WAIT, 0, 0), new Step(Action.TIMEOUT_SWEEP, 0, 0)))).isNull();
        // 아무 일도 없어서 통과한 것이 아니어야 한다.
        assertThat(coveredTransitions).containsExactly("TIMEOUT_SWEEP:IN_PROGRESS→FAILED");
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE event_type = 'STOP_ANALYSIS'",
                Integer.class)).isOne();
    }

    private static List<Step> generate(Random random) {
        Action[] actions = Action.values();
        List<Step> steps = new ArrayList<>();
        steps.add(new Step(Action.START, 0, 0));
        for (int i = 1; i < STEPS; i++) {
            steps.add(new Step(actions[random.nextInt(actions.length)],
                    random.nextInt(4) == 0 ? 1 : 0, random.nextInt(3)));
        }
        return steps;
    }

    private List<Step> shrink(List<Step> failing) {
        List<Step> current = new ArrayList<>(failing);
        for (int i = current.size() - 1; i >= 0; i--) {
            List<Step> candidate = new ArrayList<>(current);
            candidate.remove(i);
            if (run(candidate) != null) {
                current = candidate;
            }
        }
        return current;
    }

    /** @return 처음 깨진 규칙. 없으면 null. */
    private String run(List<Step> steps) {
        jdbcTemplate.execute("DELETE FROM outbox_events");
        jdbcTemplate.execute("DELETE FROM pose_data");
        jdbcTemplate.execute("DELETE FROM exercise_session_sets");
        jdbcTemplate.execute("DELETE FROM session_report_poses");
        jdbcTemplate.execute("DELETE FROM session_reports");
        jdbcTemplate.execute("DELETE FROM daily_logs");
        jdbcTemplate.execute("DELETE FROM exercise_sessions");
        List<Long> sessions = new ArrayList<>();
        Map<Long, Integer> reps = new HashMap<>();
        Map<Long, Row> before = new HashMap<>();
        for (Step step : steps) {
            try {
                apply(step, sessions, reps);
            } catch (BusinessException expected) {
                // 거절은 정상이다. 거절해 놓고 상태를 바꿨는지는 아래 규칙이 본다.
            } catch (RuntimeException e) {
                return step + " 에서 예상하지 못한 예외: " + e;
            }
            Map<Long, Row> after = snapshot();
            String violation = check(step, before, after);
            if (violation != null) {
                return step + " 뒤 " + violation;
            }
            before = after;
        }
        return null;
    }

    private void apply(Step step, List<Long> sessions, Map<Long, Integer> reps) {
        Long id = step.target() < sessions.size() ? sessions.get(sessions.size() - 1 - step.target()) : null;
        switch (step.action()) {
            case START -> sessions.add(sessionService.createSession(
                    VideoRequestDto.builder().exerciseId(squat.getId()).build(), member.getId(), "ref").getId());
            case SHORT_WAIT -> clock.advance(Duration.ofMinutes(1 + step.value()));
            case LONG_WAIT -> clock.advance(Duration.ofMinutes(50));
            case TIMEOUT_SWEEP -> AopTestUtils.<SessionTimeoutScheduler>getUltimateTargetObject(timeoutScheduler)
                    .checkAndTimeoutSessions();
            case SAVE_REP -> {
                if (id != null) {
                    saveRep(id, reps.merge(id, 1, Integer::sum));
                }
            }
            case END -> {
                if (id != null) {
                    sessionService.endSession(id, member.getId());
                }
            }
            case AI_COMPLETE -> {
                if (id != null) {
                    sessionService.completeSession(SessionCompletion.builder()
                            .sessionId(id).totalReps(step.value())
                            .avgSyncRate(80).maxSyncRate(90).minSyncRate(70).build());
                }
            }
            case REATTACH_CHECK -> {
                if (id != null) {
                    sessionService.findReattachableSession(id, member.getId());
                }
            }
            case DELETE -> {
                if (id != null) {
                    sessionService.deleteSession(id, member.getId());
                }
            }
        }
    }

    /** AI 가 rep 을 저장하는 것과 같은 모양 — created_at 은 세션 시작 시각이다. */
    private void saveRep(Long sessionId, int repNumber) {
        jdbcTemplate.update("INSERT INTO pose_data (session_id, rep_number, timestamp_sec, joint_coordinates, "
                        + "sync_rate, smoothed_knee_angle, created_at) "
                        + "SELECT id, ?, ?, '{}', 80, 90, start_time FROM exercise_sessions WHERE id = ?",
                repNumber, repNumber, sessionId);
        jdbcTemplate.update("UPDATE exercise_sessions SET last_active_at = ? WHERE id = ? AND status = 'IN_PROGRESS'",
                LocalDateTime.now(clock), sessionId);
    }

    private Map<Long, Row> snapshot() {
        Map<Long, Row> rows = new HashMap<>();
        jdbcTemplate.query("SELECT id, status, end_time, total_reps FROM exercise_sessions", rs -> {
            var end = rs.getTimestamp("end_time");
            rows.put(rs.getLong("id"), new Row(rs.getString("status"),
                    end == null ? null : end.toLocalDateTime(), rs.getInt("total_reps")));
        });
        return rows;
    }

    private String check(Step step, Map<Long, Row> before, Map<Long, Row> after) {
        long inProgress = after.values().stream().filter(r -> r.status().equals("IN_PROGRESS")).count();
        if (inProgress > 1) {
            return "진행 중 세션이 " + inProgress + "개";
        }
        for (var entry : before.entrySet()) {
            Row was = entry.getValue();
            Row now = after.get(entry.getKey());
            if (now == null) {
                if (was.status().equals("IN_PROGRESS")) {
                    return "진행 중 세션이 지워졌다";
                }
                continue;
            }
            if (!was.status().equals(now.status())) {
                coveredTransitions.add(step.action() + ":" + was.status() + "→" + now.status());
                boolean allowed = was.status().equals("IN_PROGRESS")
                        || (was.status().equals("FAILED") && now.status().equals("COMPLETED"));
                if (!allowed) {
                    return "허용하지 않는 상태 이동 " + was.status() + "→" + now.status();
                }
            } else if (was.status().equals("COMPLETED") && !was.equals(now)) {
                return "끝난 세션의 값이 바뀌었다 " + was + " → " + now;
            }
        }
        Integer duplicated = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM (SELECT aggregate_id FROM outbox_events "
                + "GROUP BY aggregate_id, event_type HAVING COUNT(*) > 1) d", Integer.class);
        if (duplicated != null && duplicated > 0) {
            return "같은 세션에 같은 이벤트가 두 번 적재됐다";
        }
        // 일지의 운동 시간 = 남아 있는 «측정된 완료 세션» 의 분 합. 지우면 다시 세므로 삭제 뒤에도 맞아야 한다.
        long expected = 0;
        for (Map<String, Object> s : jdbcTemplate.queryForList("SELECT start_time, end_time FROM exercise_sessions "
                + "WHERE status = 'COMPLETED' AND (total_reps > 0 OR avg_sync_rate IS NOT NULL)")) {
            expected += Duration.between(((java.sql.Timestamp) s.get("start_time")).toLocalDateTime(),
                    ((java.sql.Timestamp) s.get("end_time")).toLocalDateTime()).toMinutes();
        }
        Long logged = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(total_exercise_time), 0) FROM daily_logs", Long.class);
        if (logged == null || logged != expected) {
            return "일지의 운동 시간 " + logged + "분, 세션 합 " + expected + "분";
        }
        return null;
    }
}
