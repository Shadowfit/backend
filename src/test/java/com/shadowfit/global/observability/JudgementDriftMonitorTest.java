package com.shadowfit.global.observability;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.shadowfit.global.observability.JudgementDriftMonitor.Change;
import com.shadowfit.global.observability.JudgementDriftMonitor.Signal;
import com.shadowfit.support.JobRunRecorders;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("스쿼트 판정이 달라졌는지 매일 보기 (#1429)")
class JudgementDriftMonitorTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 30, 4, 55);
    private static final long SQUAT = 1;
    private static final long LUNGE = 2;

    private JdbcTemplate jdbc;
    private SimpleMeterRegistry registry;
    private JudgementDriftMonitor monitor;

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:drift-" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", ""));
        jdbc.execute("CREATE TABLE exercises (id BIGINT PRIMARY KEY, code VARCHAR(32))");
        jdbc.execute("CREATE TABLE exercise_sessions (id BIGINT AUTO_INCREMENT PRIMARY KEY, member_id BIGINT, exercise_id BIGINT, "
                + "start_time DATETIME, total_reps INT, avg_sync_rate DECIMAL(5,2), status VARCHAR(20), "
                + "completed_without_ai TINYINT DEFAULT 0, pose_model VARCHAR(30), judgement_rule VARCHAR(40))");
        jdbc.execute("CREATE TABLE exercise_rejected_attempts (id BIGINT AUTO_INCREMENT PRIMARY KEY, session_id BIGINT)");
        jdbc.execute("CREATE TABLE session_delivery (session_id BIGINT PRIMARY KEY, ai_frames_received INT, ai_frames_judged INT)");
        jdbc.update("INSERT INTO exercises VALUES (1, 'SQUAT'), (2, 'LUNGE')");
        registry = new SimpleMeterRegistry();
        monitor = new JudgementDriftMonitor(jdbc, registry, Clock.fixed(NOW.atZone(SEOUL).toInstant(), SEOUL), JobRunRecorders.NONE);
        monitor.registerGauges();
    }

    private void session(long member, int daysAgo, long exercise, int reps, String model) {
        jdbc.update("INSERT INTO exercise_sessions (member_id, exercise_id, start_time, total_reps, avg_sync_rate, status, pose_model, "
                + "judgement_rule) VALUES (?, ?, ?, ?, ?, 'COMPLETED', ?, 'r2-80-60')",
                member, exercise, NOW.minusDays(daysAgo), reps, reps == 0 ? null : 80, model);
    }

    /** 회원 {@code from}~{@code to} 가 앞 기간과 최근에 한 번씩 운동한다. */
    private void members(int from, int to, long exercise, int before, int now, String model) {
        for (int m = from; m <= to; m++) {
            session(m, 20, exercise, before, model);
            session(m, 3, exercise, now, model);
        }
    }

    private double gauge(String signal) {
        return registry.get(JudgementDriftMonitor.METRIC).tag("signal", signal).gauge().value();
    }

    @Test
    @DisplayName("규칙은 측정 도구(ai-server/tests/judgement_drift.py)와 같은 답을 낸다")
    void sameAnswersAsTheExperiment() {
        JsonNode cases = new ObjectMapper().readTree(
                Path.of("..", "ai-server", "tests", "fixtures", "judgement_drift_cases.json").toFile());
        assertThat(cases).isNotEmpty();
        for (JsonNode c : cases) {
            Signal signal = Signal.valueOf(c.get("signal").asText().toUpperCase());
            assertThat(Change.between(repeated(c.get("recent")), repeated(c.get("base"))).drifted(signal))
                    .as(c.get("why").asText()).isEqualTo(c.get("drifted").asBoolean());
        }
    }

    private static List<Double> repeated(JsonNode pairs) {
        List<Double> out = new ArrayList<>();
        for (JsonNode p : pairs) {
            for (int i = 0; i < p.get(1).asInt(); i++) {
                out.add(p.get(0).asDouble());
            }
        }
        return out;
    }

    @Test
    @DisplayName("그대로면 0, 횟수가 안 세지면 그 신호만 오르고, 돌아오면 다시 0")
    void zeroReps() {
        members(1, 30, SQUAT, 10, 10, "full");
        monitor.refresh();
        assertThat(gauge("zero_reps")).isZero();
        assertThat(gauge("reps")).isZero();

        jdbc.update("UPDATE exercise_sessions SET total_reps = 0, avg_sync_rate = NULL WHERE start_time > ?", NOW.minusDays(7));
        monitor.refresh();
        assertThat(gauge("zero_reps")).as("전체와 full 모델").isEqualTo(2);
        assertThat(gauge("reps")).isEqualTo(2);
        assertThat(gauge("score")).as("최근 점수가 없으면 비교하지 않는다").isZero();

        jdbc.update("UPDATE exercise_sessions SET total_reps = 10");
        monitor.refresh();
        assertThat(gauge("zero_reps")).isZero();
    }

    @Test
    @DisplayName("한 관절 모델만 망가져 전체에 묻혀도 그 모델에서 잡는다")
    void oneModelOnly() {
        for (int m = 1; m <= 400; m++) {
            session(m, 20, SQUAT, 10, "full");
            session(m, 3, SQUAT, 10, "full");
        }
        members(401, 430, SQUAT, 10, 0, "lite");
        monitor.refresh();
        assertThat(gauge("zero_reps")).isEqualTo(1);
    }

    @Test
    @DisplayName("미인정 시도와 판정하지 못한 프레임도 본다")
    void rejectedAndUnjudged() {
        members(1, 30, SQUAT, 4, 4, null);
        jdbc.update("INSERT INTO session_delivery SELECT id, 200, CASE WHEN start_time > ? THEN 120 ELSE 196 END FROM exercise_sessions",
                NOW.minusDays(7));
        jdbc.update("INSERT INTO exercise_rejected_attempts (session_id) SELECT id FROM exercise_sessions WHERE start_time > ?",
                NOW.minusDays(7));
        monitor.refresh();
        assertThat(gauge("rejected")).isEqualTo(1);
        assertThat(gauge("unjudged")).isEqualTo(1);
        assertThat(gauge("reps")).isZero();
    }

    @Test
    @DisplayName("다른 종목, AI 없이 끝난 세션, 끝나지 않은 세션, 오늘 세션은 보지 않는다")
    void ignored() {
        members(1, 30, SQUAT, 10, 10, null);
        members(1, 30, LUNGE, 10, 0, null);
        for (int m = 1; m <= 30; m++) {
            session(m, 2, SQUAT, 0, "without-ai");
            session(m, 2, SQUAT, 0, "failed");
            session(m, 0, SQUAT, 0, null);
        }
        jdbc.update("UPDATE exercise_sessions SET completed_without_ai = 1 WHERE pose_model = 'without-ai'");
        jdbc.update("UPDATE exercise_sessions SET status = 'FAILED' WHERE pose_model = 'failed'");
        monitor.refresh();
        assertThat(gauge("zero_reps")).isZero();
    }

    @Test
    @DisplayName("세지 못하면 앞서 찾은 값을 그대로 둔다")
    void keepsLastValueOnFailure() {
        members(1, 30, SQUAT, 10, 0, null);
        monitor.refresh();
        jdbc.execute("DROP TABLE session_delivery");
        monitor.refresh();
        assertThat(gauge("zero_reps")).isEqualTo(1);
    }
}
