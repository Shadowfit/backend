package com.shadowfit.integration;

import com.shadowfit.dto.consent.ConsentItemDto;
import com.shadowfit.dto.onboarding.OnboardingRequestDto;
import com.shadowfit.model.member.ConsentType;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.service.exercise.PoseDataPartitionScheduler;
import com.shadowfit.service.exercise.SessionTimeoutScheduler;
import com.shadowfit.service.member.ConsentService;
import com.shadowfit.service.member.ErasureReplayService;
import com.shadowfit.service.member.HealthConsentWithdrawalService;
import com.shadowfit.service.member.HealthWithdrawalReplayService;
import com.shadowfit.service.member.OnboardingService;
import com.shadowfit.service.outbox.OutboxRetentionCleaner;
import com.shadowfit.support.MySqlContainerSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.ActiveProfiles;

import javax.sql.DataSource;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 정기 작업이 잠금 시간({@code lockAtMostFor})보다 오래 멈췄다가 깨어나면 무엇이 망가지나 (#1562).
 *
 * <p>스레드 둘이 서버 둘을 대신한다. A 를 정한 SQL 을 보내기 바로 앞에서 세우고, 잠금 시간이 지난 것으로 만든 뒤 B 를 끝까지
 * 돌리고 A 를 깨운다. MySQL·ShedLock·작업 빈은 모두 진짜다. 조건과 판정은
 * {@code loadtest/results/scheduler-lock-overlap-2027-01-02/README.md}.
 */
@SpringBootTest(properties = {"scheduling.enabled=false", "spring.grpc.server.enabled=false", "shedlock.enabled=true",
        // B 가 A 의 행 잠금을 기다리는 시간. 운영(기본 50초)보다 짧게 해 시험을 줄인다
        "spring.datasource.hikari.connection-init-sql=SET SESSION innodb_lock_wait_timeout = 3"})
@ActiveProfiles("race")
@DisplayName("정기 작업이 잠금 시간보다 오래 멈췄다 깨어날 때 (#1562)")
class JobLockOverlapRaceTest extends MySqlContainerSupport {

    private static final int REPEAT = Integer.getInteger("overlap.repeat", 1);
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    /** 이 스레드가 멈출 자리. */
    private record Pause(Pattern before, CountDownLatch reached, CountDownLatch release) {
        private static final ThreadLocal<Pause> CURRENT = new ThreadLocal<>();

        static void check(String sql) {
            Pause p = CURRENT.get();
            if (p == null || sql.contains("shedlock") || !p.before.matcher(sql).find()) {
                return;
            }
            CURRENT.remove();
            p.reached.countDown();
            try {
                if (!p.release.await(60, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("깨우지 않았다");
                }
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    @TestConfiguration
    static class PausingDataSource {
        @Bean
        static BeanPostProcessor pausing() {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String name) {
                    if (!(bean instanceof DataSource ds) || !name.equals("dataSource")) {
                        return bean;
                    }
                    return new DelegatingDataSource(ds) {
                        @Override
                        public Connection getConnection() throws SQLException {
                            return watch(super.getConnection(), Connection.class);
                        }
                    };
                }
            };
        }

        private static <T> T watch(Object target, Class<T> type) {
            InvocationHandler h = (proxy, m, args) -> {
                if (args != null && args.length > 0 && args[0] instanceof String sql
                        && (m.getName().startsWith("prepare") || m.getName().startsWith("execute"))) {
                    Pause.check(sql);
                }
                try {
                    Object r = m.invoke(target, args);
                    return m.getName().equals("createStatement") ? watch(r, Statement.class) : r;
                } catch (InvocationTargetException e) {
                    throw e.getCause();
                }
            };
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, h));
        }
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private MemberRepository members;
    @Autowired private SessionTimeoutScheduler timeout;
    @Autowired private PoseDataPartitionScheduler partition;
    @Autowired private OutboxRetentionCleaner outbox;
    @Autowired private ErasureReplayService erasure;
    @Autowired private HealthWithdrawalReplayService health;
    @Autowired private HealthConsentWithdrawalService withdrawals;
    @Autowired private ConsentService consents;
    @Autowired private OnboardingService onboarding;

    /** 작업 하나의 준비·그 사이 생긴 일·최종 상태. */
    private interface Scenario {
        void prepare();

        /** A 가 멈춘 사이, B 가 돌기 전에 생긴 일. */
        default void before() {
        }

        /** A 가 멈춘 사이, B 가 돌고 난 뒤 생긴 일. */
        default void after() {
        }

        /** 지우거나 바뀌면 안 되는 것까지 포함한 최종 상태. */
        String state();
    }

    private record Case(String job, String lock, Runnable run, String stop, Pattern pause, boolean event, Scenario s,
                        String expected, String expectedQuiet) {
    }

    // ── 공통 ──

    private Long member(String email) {
        return members.saveAndFlush(Member.builder().email(email).username("ov" + System.nanoTime() % 1_000_000_000L)
                .password("x").role(UserRole.USER).build()).getId();
    }

    private void expire(String lock) {
        jdbc.update("UPDATE shedlock SET lock_until = UTC_TIMESTAMP(3) - INTERVAL 1 SECOND WHERE name = ?", lock);
    }

    private void clean() {
        jdbc.update("DELETE FROM job_runs");
        jdbc.update("DELETE FROM outbox_events");
        jdbc.update("DELETE FROM member_erasures");
        jdbc.update("DELETE s FROM exercise_sessions s JOIN users u ON u.id = s.member_id WHERE u.username LIKE 'ov%'");
        jdbc.update("DELETE FROM users WHERE username LIKE 'ov%'");
    }

    /** @return {최종 상태, 실행 기록, 그 사이 일이 일어났나} */
    private String[] overlap(Case c) throws Exception {
        clean();
        c.s.prepare();
        expire(c.lock);
        CountDownLatch reached = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Void> a = CompletableFuture.runAsync(() -> {
            Pause.CURRENT.set(new Pause(c.pause, reached, release));
            try {
                c.run.run();
            } finally {
                Pause.CURRENT.remove();
            }
        });
        String event;
        try {
            assertThat(reached.await(20, TimeUnit.SECONDS)).as("A 가 %s %s 에서 멈춰야 한다", c.job, c.stop).isTrue();
            boolean happened = c.event && happens(c.s::before);
            c.run.run(); // 잠금 시간이 남았으면 B 는 돌지 않는다
            String heldBy = jdbc.queryForObject("SELECT CAST(locked_at AS CHAR) FROM shedlock WHERE name = ?", String.class, c.lock);
            expire(c.lock);
            c.run.run();
            assertThat(jdbc.queryForObject("SELECT CAST(locked_at AS CHAR) FROM shedlock WHERE name = ?", String.class, c.lock))
                    .as("잠금 시간이 지나면 B 가 잠금을 잡는다").isNotEqualTo(heldBy);
            happened = happened && happens(c.s::after);
            event = happened ? "있음" : c.event ? "막힘" : "없음";
        } finally {
            release.countDown();
        }
        a.get(60, TimeUnit.SECONDS);
        return new String[]{c.s.state(), String.join("+", jdbc.queryForList("SELECT CONCAT(status, COALESCE(CONCAT(':', error), '')) "
                + "FROM job_runs WHERE job_name = ? ORDER BY id", String.class, c.lock)), event};
    }

    /** A 가 트랜잭션 도중에 멈춰 행을 쥐고 있으면 그 사이의 일이 잠금을 기다리다 실패한다. */
    private static boolean happens(Runnable event) {
        try {
            event.run();
            return true;
        } catch (CannotAcquireLockException | DataIntegrityViolationException e) {
            return false;
        }
    }

    // ── 작업별 ──

    private final class TimeoutCase implements Scenario {
        private Long session;

        @Override
        public void prepare() {
            Long m = member("ov-timeout@test.com");
            jdbc.update("INSERT INTO exercise_sessions (member_id, exercise_id, start_time, last_active_at, status) "
                    + "SELECT ?, MIN(id), ?, ?, 'IN_PROGRESS' FROM exercises", m, LocalDateTime.now().minusMinutes(25), LocalDateTime.now().minusMinutes(15));
            session = jdbc.queryForObject("SELECT id FROM exercise_sessions WHERE member_id = ?", Long.class, m);
        }

        /** 끊겼던 앱이 다시 좌표를 보냈다 — PoseDataService 가 쓰는 SQL 이다. */
        @Override
        public void before() {
            jdbc.update("UPDATE exercise_sessions SET last_active_at = ? WHERE id = ?", LocalDateTime.now(), session);
        }

        @Override
        public String state() {
            return jdbc.queryForObject("SELECT CONCAT(status, ' 통보 ', (SELECT COUNT(*) FROM outbox_events o WHERE o.aggregate_id = s.id)) "
                    + "FROM exercise_sessions s WHERE id = ?", String.class, session);
        }
    }

    private final class PartitionCase implements Scenario {
        private final YearMonth now = YearMonth.now(SEOUL);

        private String name(YearMonth m) {
            return "p%04d_%02d".formatted(m.getYear(), m.getMonthValue());
        }

        private String one(YearMonth m) {
            return "PARTITION " + name(m) + " VALUES LESS THAN (UNIX_TIMESTAMP('" + m.plusMonths(1).atDay(1) + " 00:00:00')), ";
        }

        @Override
        public void prepare() {
            JdbcTemplate root = new JdbcTemplate(new DriverManagerDataSource(MYSQL.getJdbcUrl(), "root", MYSQL.getPassword()));
            root.update("DELETE FROM pose_data");
            root.execute("ALTER TABLE pose_data PARTITION BY RANGE (UNIX_TIMESTAMP(created_at)) (" + one(now.minusMonths(3))
                    + one(now.minusMonths(2)) + one(now.minusMonths(1)) + one(now) + "PARTITION pfuture VALUES LESS THAN MAXVALUE)");
            row(now.minusMonths(3), 1);
            row(now.minusMonths(2), 2);
            row(now.minusMonths(1), 3);
            row(now, 4);
        }

        private void row(YearMonth month, long session) {
            jdbc.update("INSERT INTO pose_data (session_id, rep_number, timestamp_sec, joint_coordinates, sync_rate, created_at) "
                    + "VALUES (?, 1, 0.0, JSON_ARRAY(), 50.00, ?)", session, month.atDay(1).atStartOfDay());
        }

        /** B 가 만든 다음 달 파티션에 행이 들어간 뒤 A 가 깨어난다. */
        @Override
        public void after() {
            row(now.plusMonths(1), 5);
        }

        @Override
        public String state() {
            return String.join(",", jdbc.queryForList("SELECT partition_name FROM information_schema.partitions WHERE table_schema = DATABASE() "
                    + "AND table_name = 'pose_data' ORDER BY partition_ordinal_position", String.class))
                    + " 행 " + jdbc.queryForList("SELECT session_id FROM pose_data ORDER BY session_id", Long.class);
        }

        String expected(boolean event) {
            return String.join(",", name(now.minusMonths(1)), name(now), name(now.plusMonths(1)), name(now.plusMonths(2)), "pfuture")
                    + " 행 " + (event ? "[3, 4, 5]" : "[3, 4]");
        }
    }

    private final class OutboxCase implements Scenario {
        private void row(long id, String status, int daysOld) {
            jdbc.update("INSERT INTO outbox_events (aggregate_type, aggregate_id, event_type, payload, status, created_at) "
                    + "VALUES ('SESSION', ?, 'STOP_ANALYSIS', '{}', ?, ?)", id, status, LocalDateTime.now().minusDays(daysOld));
        }

        @Override
        public void prepare() {
            row(1, "SENT", 10);
            row(2, "FAILED", 100);
            row(3, "FAILED", 100);
            row(4, "PENDING", 100);
            row(5, "FAILED", 20);
            row(6, "SENT", 1);
        }

        /** 관리자가 실패한 이벤트를 다시 보내게 했다. */
        @Override
        public void before() {
            jdbc.update("UPDATE outbox_events SET status = 'PENDING' WHERE aggregate_id = 3");
        }

        @Override
        public String state() {
            return jdbc.queryForList("SELECT aggregate_id FROM outbox_events ORDER BY aggregate_id", Long.class).toString();
        }
    }

    private final class ErasureCase implements Scenario {
        private static final String EMAIL = "ov-erasure@test.com";
        private Long old;

        @Override
        public void prepare() {
            old = member(EMAIL);
            jdbc.update("INSERT INTO member_erasures (member_id, member_created_at, erased_at) SELECT id, created_at, NOW() FROM users WHERE id = ?", old);
        }

        /** B 가 지운 뒤 같은 이메일로 새로 가입했다. */
        @Override
        public void after() {
            // B 가 못 지웠으면 이메일이 겹쳐 가입이 안 된다. 그대로 넣으면 DB 오류 로그에 이메일이 찍혀 CI 의 개인정보 검사에 걸린다
            if (jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE email = ?", Integer.class, EMAIL) > 0) {
                throw new DataIntegrityViolationException("이미 가입된 이메일");
            }
            member(EMAIL);
        }

        @Override
        public String state() {
            return "옛 계정 " + jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE id = ?", Integer.class, old)
                    + " 새 계정 " + jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE email = ? AND id <> ?", Integer.class, EMAIL, old)
                    + " 파기 기록 " + jdbc.queryForObject("SELECT COUNT(*) FROM member_erasures", Integer.class);
        }
    }

    private final class HealthCase implements Scenario {
        private static final String EMAIL = "ov-health@test.com";
        private Long id;

        @Override
        public void prepare() {
            id = member(EMAIL);
            agreeAndSave();
            withdrawals.withdraw(id);
            jdbc.update("UPDATE users SET height = 170, weight = 70 WHERE id = ?", id); // 복원으로 돌아온 값
        }

        private void agreeAndSave() {
            consents.record(id, List.of(new ConsentItemDto(ConsentType.HEALTH_INFO, "v1")));
            onboarding.updateOnboarding(EMAIL, OnboardingRequestDto.builder().height(171.0).weight(71.0).build());
        }

        /** B 가 지운 뒤 회원이 다시 동의하고 키와 몸무게를 적었다. */
        @Override
        public void after() {
            agreeAndSave();
        }

        @Override
        public String state() {
            return "키 " + (onboarding.readOnboarding(EMAIL).getHeight() == null ? "없음" : "있음");
        }
    }

    private List<Case> cases() {
        List<Case> out = new ArrayList<>();
        Pattern any = Pattern.compile("");
        for (boolean e : new boolean[]{false, true}) {
            String failed = "FAILED 통보 1";
            add(out, "세션 시간 초과", "sessionTimeout", timeout::checkAndTimeoutSessions, e, new TimeoutCase(), e ? "IN_PROGRESS 통보 0" : failed, failed,
                    any, "where s1_0.id=\\?", "^update exercise_sessions");
            PartitionCase p = new PartitionCase();
            add(out, "파티션", "poseDataPartition", partition::checkAndMaintainPartitions, e, p, p.expected(e), p.expected(false),
                    any, "DROP PARTITION", "REORGANIZE PARTITION");
            add(out, "이벤트 지우기", "outboxRetention", outbox::scheduledCleanup, e, new OutboxCase(), e ? "[3, 4, 5, 6]" : "[4, 5, 6]", "[4, 5, 6]",
                    any, "^delete", "^delete");
            add(out, "탈퇴 다시 처리", "erasureReplay", erasure::daily, e, new ErasureCase(),
                    "옛 계정 0 새 계정 " + (e ? 1 : 0) + " 파기 기록 1", "옛 계정 0 새 계정 0 파기 기록 1", any, "email=\\?", "^DELETE FROM member_erasures");
            add(out, "건강정보 다시 지우기", "healthWithdrawalReplay", health::daily, e, new HealthCase(), e ? "키 있음" : "키 없음", "키 없음",
                    any, "for update", "^update users");
        }
        return out;
    }

    private static void add(List<Case> out, String job, String lock, Runnable run, boolean event, Scenario s, String expected, String quiet,
                            Pattern start, String middle, String write) {
        out.add(new Case(job, lock, run, "시작", start, event, s, expected, quiet));
        out.add(new Case(job, lock, run, "중간", Pattern.compile(middle), event, s, expected, quiet));
        if (!write.equals(middle)) {
            out.add(new Case(job, lock, run, "저장 직전", Pattern.compile(write), event, s, expected, quiet));
        }
    }

    @Test
    @DisplayName("깨어난 서버가 낡은 목록으로 지우거나 닫지 않는다")
    void wakingServerDoesNoHarm() throws Exception {
        List<String> lines = new ArrayList<>(List.of("작업\t멈춘 자리\t그 사이 생긴 일\t판\t판정\t최종 상태\t기대\t실행 기록"));
        List<String> harmful = new ArrayList<>();
        for (Case c : cases()) {
            for (int i = 1; i <= REPEAT; i++) {
                String[] r = overlap(c);
                String expected = r[2].equals("있음") ? c.expected : c.expectedQuiet;
                boolean ok = r[0].equals(expected);
                String line = String.join("\t", c.job, c.stop, r[2], "" + i, ok ? "안전" : "위험", r[0], expected, r[1]);
                lines.add(line);
                if (!ok) {
                    harmful.add(line);
                }
            }
        }
        clean();
        Files.createDirectories(Path.of("build/reports"));
        Files.write(Path.of("build/reports/job-lock-overlap.tsv"), lines);
        assertThat(harmful).isEmpty();
    }
}
