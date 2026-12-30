package com.shadowfit.global.observability;

import com.shadowfit.support.JobRunRecorders;
import com.shadowfit.global.observability.DataRuleMonitor.Rule;
import com.shadowfit.service.exercise.PoseDataPartitionScheduler;
import com.shadowfit.support.MySqlContainerSupport;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.ActiveProfiles;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * §4-1 pose_data 파티션 감시 — 실 MySQL 파티션 표에서 센다(H2 에는 파티션이 없다).
 *
 * <p>«스케줄러가 멈춘 모양» 을 직접 만들어 세 규칙이 걸리는지 보고, 그 위에서 실제 {@link PoseDataPartitionScheduler} 를 한 번
 * 돌리면 세 값이 모두 0 으로 돌아오는지 본다 — 감시가 스케줄러와 같은 보존 기준을 쓰는지까지 함께 확인하는 셈이다.
 * 표는 {@code PoseDataPartitionMaintenanceRaceTest} 처럼 스크래치 DB 에 Flyway 가 만든 pose_data 를 복사해 쓴다.
 */
@SpringBootTest(properties = {"scheduling.enabled=false", "spring.grpc.server.enabled=false"})
@ActiveProfiles("race")
@DisplayName("pose_data 파티션 감시 (§4-1, 실 MySQL)")
class DataRuleMonitorPartitionRaceTest extends MySqlContainerSupport {

    private static final String SCRATCH = "pose_partition_watch";
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter BOUND = DateTimeFormatter.ofPattern("yyyy-MM-dd 00:00:00");
    private static final int RETENTION_BUFFER_MONTHS = 1; // 스케줄러 기본값과 같게

    @Autowired private JdbcTemplate appJdbc;

    private JdbcTemplate root;
    private JdbcTemplate scratch;
    private YearMonth now;
    private DataRuleMonitor monitor;

    @BeforeEach
    void setUp() {
        now = YearMonth.now(SEOUL);
        root = new JdbcTemplate(dataSource(MYSQL.getDatabaseName()));
        root.execute("DROP DATABASE IF EXISTS " + SCRATCH);
        root.execute("CREATE DATABASE " + SCRATCH);
        assertThat(appJdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables "
                + "WHERE table_schema = DATABASE() AND table_name = 'pose_data'", Integer.class)).isEqualTo(1);
        root.execute("CREATE TABLE " + SCRATCH + ".pose_data LIKE " + MYSQL.getDatabaseName() + ".pose_data");
        scratch = new JdbcTemplate(dataSource(SCRATCH));
        monitor = new DataRuleMonitor(scratch, new SimpleMeterRegistry(), Clock.system(SEOUL), RETENTION_BUFFER_MONTHS,
                java.time.Duration.ofDays(7), java.time.Duration.ofDays(90), JobRunRecorders.NONE);
    }

    @AfterEach
    void tearDown() {
        root.execute("DROP DATABASE IF EXISTS " + SCRATCH);
    }

    @Test
    @DisplayName("정상 — 버퍼 달·이번 달·앞 2개월이 있고 pfuture 가 비었으면 셋 다 0")
    void healthy() {
        partitionAs(now.minusMonths(1), now, now.plusMonths(1), now.plusMonths(2));
        insertRowIn(now, 1);

        assertThat(counts()).containsExactly(0L, 0L, 0L);
    }

    @Test
    @DisplayName("스케줄러가 멈춘 모양 — 만료 달 2개, 이번 달·다음 달 없음, 이번 달 행이 pfuture 로 감 → 스케줄러를 돌리면 셋 다 0")
    void stoppedScheduler_thenRecovered() {
        partitionAs(now.minusMonths(3), now.minusMonths(2), now.minusMonths(1));
        insertRowIn(now, 1);          // 이번 달 파티션이 없으니 pfuture 로 간다
        insertRowIn(now.plusMonths(1), 2);

        assertThat(counts())
                .as("pfuture 행 2 · 만료 달(now-3, now-2) 2 · 없는 달(now, now+1) 2")
                .containsExactly(2L, 2L, 2L);

        new PoseDataPartitionScheduler(scratch, RETENTION_BUFFER_MONTHS, 2, JobRunRecorders.NONE).checkAndMaintainPartitions();

        assertThat(counts()).as("스케줄러가 돈 뒤 — 감시와 스케줄러의 보존 기준이 같다").containsExactly(0L, 0L, 0L);
        assertThat(scratch.queryForObject("SELECT COUNT(*) FROM pose_data", Long.class))
                .as("pfuture 에 있던 행은 사라지지 않고 제 달 파티션으로 옮겨졌다").isEqualTo(2L);
    }

    @Test
    @DisplayName("파티션 표가 아니면 0 이 아니라 실패한다 — «다음 달 없음» 을 0 으로 덮지 않는다")
    void notPartitioned_fails() {
        root.execute("ALTER TABLE " + SCRATCH + ".pose_data REMOVE PARTITIONING");
        monitor.refresh();
        assertThat(monitor.lastValue(Rule.POSE_PARTITION_AHEAD_MISSING)).as("실패 → 직전 값(0) 유지, 로그 error").isZero();
        assertThatThrownBy(() -> monitor.count(Rule.POSE_PARTITION_AHEAD_MISSING)).hasMessageContaining("파티션이 없다");
    }

    /** [pfuture 행, 만료 달, 없는 달] */
    private List<Long> counts() {
        return List.of(
                monitor.count(Rule.POSE_PARTITION_FUTURE_ROWS),
                monitor.count(Rule.POSE_PARTITION_EXPIRED),
                monitor.count(Rule.POSE_PARTITION_AHEAD_MISSING));
    }

    private void partitionAs(YearMonth... months) {
        String parts = Arrays.stream(months)
                .map(m -> "PARTITION " + name(m) + " VALUES LESS THAN (" + upper(m) + ")")
                .collect(Collectors.joining(", "));
        root.execute("ALTER TABLE " + SCRATCH + ".pose_data PARTITION BY RANGE (UNIX_TIMESTAMP(created_at)) ("
                + parts + ", PARTITION pfuture VALUES LESS THAN MAXVALUE)");
    }

    private void insertRowIn(YearMonth month, long sessionId) {
        scratch.update("INSERT INTO pose_data (session_id, rep_number, timestamp_sec, joint_coordinates, sync_rate, created_at) "
                        + "VALUES (?, 1, 0.0, JSON_ARRAY(), 50.00, ?)",
                sessionId, month.atDay(1).atStartOfDay().plusHours(12));
    }

    private static String upper(YearMonth month) {
        LocalDateTime bound = month.plusMonths(1).atDay(1).atStartOfDay();
        return "UNIX_TIMESTAMP('" + bound.format(BOUND) + "')";
    }

    private static String name(YearMonth month) {
        return "p%04d_%02d".formatted(month.getYear(), month.getMonthValue());
    }

    /** root 로 붙는다 — 앱 계정은 CREATE DATABASE 를 못 한다(PoseDataPartitionMaintenanceRaceTest 와 같은 방법). */
    private static DriverManagerDataSource dataSource(String database) {
        String url = MYSQL.getJdbcUrl().replaceFirst("/" + MYSQL.getDatabaseName() + "(\\?|$)", "/" + database + "$1");
        return new DriverManagerDataSource(url, "root", MYSQL.getPassword());
    }
}
