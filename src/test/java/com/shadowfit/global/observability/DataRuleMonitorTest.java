package com.shadowfit.global.observability;

import com.shadowfit.support.JobRunRecorders;
import com.shadowfit.global.observability.DataRuleMonitor.Rule;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * §4-8 데이터 규칙 점검 — 쿼리를 H2(MySQL 모드)에 실제로 돌린다. 표는 운영 스키마(V1__baseline.sql)에서 쓰는 열만 옮겼다.
 * 규칙마다 «걸려야 하는 행» 과 «걸리면 안 되는 행» 을 함께 넣어, 조건이 너무 넓거나 좁은 것을 둘 다 잡는다.
 */
@DisplayName("데이터 규칙 야간 점검 (§4-8)")
class DataRuleMonitorTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 11, 4, 40);

    private JdbcTemplate jdbc;
    private SimpleMeterRegistry registry;
    private DataRuleMonitor monitor;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:datarule-" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE outbox_events (id BIGINT AUTO_INCREMENT PRIMARY KEY, event_type VARCHAR(50) NOT NULL, "
                + "payload VARCHAR(1000) NOT NULL, status VARCHAR(20) NOT NULL, created_at TIMESTAMP NOT NULL)");
        jdbc.execute("CREATE TABLE exercise_sessions (id BIGINT AUTO_INCREMENT PRIMARY KEY, status VARCHAR(20), "
                + "start_time DATETIME NOT NULL)");
        jdbc.execute("CREATE TABLE job_runs (id BIGINT AUTO_INCREMENT PRIMARY KEY, job_name VARCHAR(64), "
                + "target_date DATE, status VARCHAR(20))");
        registry = new SimpleMeterRegistry();
        Clock clock = Clock.fixed(NOW.atZone(SEOUL).toInstant(), SEOUL);
        monitor = new DataRuleMonitor(jdbc, registry, clock, 1,
                Duration.ofDays(7).plusHours(1), Duration.ofDays(90).plusHours(1), JobRunRecorders.NONE);
        monitor.registerGauges();
    }

    private void outbox(String type, String status, String payload, LocalDateTime createdAt) {
        jdbc.update("INSERT INTO outbox_events (event_type, payload, status, created_at) VALUES (?, ?, ?, ?)",
                type, payload, status, createdAt);
    }

    private void session(String status, LocalDateTime start) {
        jdbc.update("INSERT INTO exercise_sessions (status, start_time) VALUES (?, ?)", status, start);
    }

    private double gauge(String rule) {
        return registry.get(DataRuleMonitor.METRIC).tag("rule", rule).gauge().value();
    }

    @Test
    @DisplayName("정상 데이터면 모든 규칙이 0")
    void cleanDataIsZero() {
        outbox("PURGE_MEMBER_DATA", "SENT", "{\"sessionIds\":[1,2]}", NOW.minusDays(1));
        session("COMPLETED", NOW.minusDays(1));
        monitor.refresh();
        // pose_data 파티션 규칙(§4-1)은 H2 에 파티션이 없어 여기서 못 센다 — DataRuleMonitorPartitionRaceTest(실 MySQL)가 본다.
        for (Rule r : new Rule[]{Rule.MEMBER_PURGE_OVERDUE, Rule.STALE_IN_PROGRESS_SESSION, Rule.OUTBOX_PAYLOAD_EMAIL,
                Rule.OUTBOX_RETENTION_OVERDUE}) {
            assertThat(gauge(r.tag)).as(r.tag).isZero();
        }
    }

    @Test
    @DisplayName("탈퇴 삭제 이벤트: 1시간이 지나도 SENT 가 아니면 센다(FAILED·PENDING 모두), 막 생긴 것과 다른 종류는 안 센다")
    void purgeOverdue() {
        outbox("PURGE_MEMBER_DATA", "FAILED", "{\"photos\":[\"a.jpg\"]}", NOW.minusDays(3));
        outbox("PURGE_MEMBER_DATA", "PENDING", "{\"sessionIds\":[7]}", NOW.minusHours(2));
        outbox("PURGE_MEMBER_DATA", "PENDING", "{\"sessionIds\":[8]}", NOW.minusMinutes(10)); // 아직 기한 안
        outbox("PURGE_MEMBER_DATA", "SENT", "{\"sessionIds\":[9]}", NOW.minusDays(2));
        outbox("STOP_ANALYSIS", "FAILED", "{}", NOW.minusDays(2));                            // 다른 종류
        monitor.refresh();
        assertThat(gauge("member_purge_overdue")).isEqualTo(2);
    }

    @Test
    @DisplayName("outbox 보존 기한: 기한과 정리 주기를 넘긴 SENT·FAILED 만 센다 (#1447)")
    void outboxRetentionOverdue() {
        outbox("STOP_ANALYSIS", "SENT", "{}", NOW.minusDays(8));
        outbox("STOP_ANALYSIS", "FAILED", "{}", NOW.minusDays(91));
        outbox("STOP_ANALYSIS", "SENT", "{}", NOW.minusDays(7).minusMinutes(30)); // 다음 정리 차례를 기다리는 중
        outbox("STOP_ANALYSIS", "FAILED", "{}", NOW.minusDays(8));                // FAILED 는 90일
        outbox("STOP_ANALYSIS", "PENDING", "{}", NOW.minusDays(200));             // PENDING 은 지우지 않는다
        monitor.refresh();
        assertThat(gauge("outbox_retention_overdue")).isEqualTo(2);
    }

    private void jobRun(String job, int daysAgo, String status) {
        jdbc.update("INSERT INTO job_runs (job_name, target_date, status) VALUES (?, ?, ?)",
                job, NOW.toLocalDate().minusDays(daysAgo), status);
    }

    @Test
    @DisplayName("하루 작업: 어제 성공이 없는 작업만 센다 — 실패 뒤 성공, 오늘 처음 생긴 작업은 안 센다 (#1453)")
    void dailyJobMissed() {
        jobRun("done", 2, "SUCCESS");
        jobRun("done", 1, "FAILED");
        jobRun("done", 1, "SUCCESS");
        jobRun("not-run", 2, "SUCCESS");
        jobRun("not-run", 0, "SUCCESS");
        jobRun("died", 1, "ABANDONED");
        jobRun("new-today", 0, "SUCCESS");
        monitor.refresh();
        assertThat(gauge("daily_job_missed")).isEqualTo(2);
    }

    @Test
    @DisplayName("IN_PROGRESS 세션: 6시간 넘은 것만 센다")
    void staleSessions() {
        session("IN_PROGRESS", NOW.minusHours(7));
        session("IN_PROGRESS", NOW.minusMinutes(20));
        session("COMPLETED", NOW.minusDays(5));
        monitor.refresh();
        assertThat(gauge("stale_in_progress_session")).isEqualTo(1);
    }

    @Test
    @DisplayName("outbox 페이로드에 이메일이 있으면 센다 — id·파일 이름은 안 센다")
    void emailInPayload() {
        outbox("PUSH_NOTIFICATION", "SENT", "{\"to\":\"minsu@example.com\"}", NOW.minusDays(1));
        outbox("PURGE_MEMBER_DATA", "SENT", "{\"photos\":[\"3f2a9c1e-7b4d-4e2a-9f10-2c5d8e6a1b3f.jpg\"]}"  /* 실제 저장 이름 = UUID.확장자 (FeedPhotoStorage) */, NOW.minusDays(1));
        outbox("SESSION_COMPLETED", "SENT", "{\"sessionId\":12}", NOW.minusDays(1));
        monitor.refresh();
        assertThat(gauge("outbox_payload_email")).isEqualTo(1);
    }

    @Test
    @DisplayName("규칙 하나가 실패해도 나머지는 세고, 실패한 규칙은 직전 값을 지킨다(0 으로 덮지 않는다)")
    void failureKeepsPreviousValue() {
        session("IN_PROGRESS", NOW.minusHours(7));
        outbox("PURGE_MEMBER_DATA", "FAILED", "{}", NOW.minusDays(1));
        monitor.refresh();
        assertThat(gauge("member_purge_overdue")).isEqualTo(1);

        jdbc.execute("DROP TABLE outbox_events");
        session("IN_PROGRESS", NOW.minusHours(8));
        monitor.refresh();
        assertThat(gauge("member_purge_overdue")).as("실패 → 직전 값 유지").isEqualTo(1);
        assertThat(gauge("stale_in_progress_session")).as("다른 규칙은 계속 센다").isEqualTo(2);
    }

}
