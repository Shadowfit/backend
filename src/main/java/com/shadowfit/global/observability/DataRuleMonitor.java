package com.shadowfit.global.observability;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * «있으면 안 되는 상태» 를 매일 세서 게이지로 낸다 (decisions/automation-and-data-pipeline-candidates.md §4-8).
 *
 * <p>정상이면 모든 규칙이 0 이다. 0 이 아니면 그 자체로 사건이다 — 호스트 스크립트(infra/host/alarm/publish-outbox-failed.sh)가
 * 합계를 CloudWatch {@code ShadowFit/DataRuleViolations} 로 올리고, 0 을 넘으면 알람이 Discord 로 간다(alarm.tf).
 * Prometheus 는 운영에서 기본으로 꺼져 있어서(§2-3) 게이지만으로는 아무도 보지 않는다 — 그래서 알람 경로까지 잇는다.
 *
 * <p><b>세기만 하고 고치지 않는다.</b> 원인이 규칙마다 다르고(발행기 결함, 스케줄러 정지, 코드가 개인정보를 페이로드에 넣음),
 * 자동으로 지우면 원인이 사라져 버린다. 고아 pose_data 는 이미 {@code PoseDataOrphanMonitor} 가 따로 센다.
 *
 * <p>읽기 전용이라 여러 서버에서 겹쳐 돌아도 결과는 같다. ShedLock 은 쿼리 낭비만 막는다.
 *
 * <p><b>pose_data 파티션 세 규칙(§4-1).</b> {@code PoseDataPartitionScheduler}(매일 04:00)가 멈추면 INSERT 는 실패하지 않고
 * {@code pfuture}(MAXVALUE)로 들어간다. 그 행은 월 파티션이 아니라 DROP 대상이 아니므로 <b>보존 기간이 지나도 지워지지 않는다</b>
 * (개인정보 파기). 나중에 스케줄러가 살아나면 큰 pfuture 를 REORGANIZE 하느라 오래 잠근다. 그래서 행이 pfuture 로 가기
 * <b>전에</b>(이번 달·다음 달 파티션 없음) 먼저 알리고, 이미 간 행과 안 지워진 만료 달도 센다. 04:40 은 스케줄러 뒤라
 * 정상이면 셋 다 0 이다.
 */
@Slf4j
@Service
public class DataRuleMonitor {

    public static final String METRIC = "shadowfit.data.rule.violations";
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    /**
     * 삭제 이벤트가 끝나야 하는 시간. 발행기는 재시도 10번·백오프 상한 5분이라 늦어도 약 30분 안에 SENT 나 FAILED 가 된다
     * (application.yml {@code outbox:} 머리말). 1시간이 지나도 SENT 가 아니면 «지체 없이 파기» 가 안 된 것이다.
     */
    static final Duration PURGE_DEADLINE = Duration.ofHours(1);

    /**
     * 진행 중 세션이 이만큼 지나도 IN_PROGRESS 면 타임아웃 스케줄러가 걷지 못한 것이다. 스케줄러는 매분 돌고
     * 유휴 10분 + 여유 30분이면 닫는다(SessionTimeoutScheduler) — 6시간은 «스케줄러가 멈췄다» 만 잡는 넉넉한 값이다.
     */
    static final Duration STALE_SESSION = Duration.ofHours(6);

    /** 이메일 모양. outbox 페이로드에는 id 만 들어가야 한다(tasks/38 A3 «미확인» 항목). MySQL 8 과 H2 둘 다 REGEXP_LIKE 를 안다. */
    static final String EMAIL_PATTERN = "[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}";

    enum Rule {
        /** 탈퇴 회원의 좌표·사진 삭제 이벤트가 기한 안에 끝나지 않았다 — 개인정보보호법 제21조 «지체 없이 파기» 의 증거가 깨진다. */
        MEMBER_PURGE_OVERDUE("member_purge_overdue",
                "SELECT COUNT(*) FROM outbox_events WHERE event_type = 'PURGE_MEMBER_DATA' AND status <> 'SENT' AND created_at < ?"),
        /** 오래전에 끝났어야 할 IN_PROGRESS 세션 — 타임아웃 스케줄러가 멈췄거나 닫는 데 실패한다. */
        STALE_IN_PROGRESS_SESSION("stale_in_progress_session",
                "SELECT COUNT(*) FROM exercise_sessions WHERE status = 'IN_PROGRESS' AND start_time < ?"),
        /** outbox 페이로드에 이메일 같은 개인정보가 들어 있다 — 페이로드는 90일까지 남고 로그에도 찍힌다. */
        OUTBOX_PAYLOAD_EMAIL("outbox_payload_email",
                "SELECT COUNT(*) FROM outbox_events WHERE REGEXP_LIKE(payload, ?)"),
        /**
         * 보존 기한(SENT {@code outbox.retention.sent-days}, FAILED {@code failed-days})이 지났는데 남은 outbox 행 (#1447).
         * 여유는 정리 주기 하나다 — 정리기({@code OutboxRetentionCleaner})는 한 번 돌 때 지울 것을 끝까지 지우므로, 정상 0.
         */
        OUTBOX_RETENTION_OVERDUE("outbox_retention_overdue",
                "SELECT COUNT(*) FROM outbox_events WHERE (status = 'SENT' AND created_at < ?) "
                + "OR (status = 'FAILED' AND created_at < ?)"),
        /** pfuture(MAXVALUE)에 들어간 행 — 월 파티션이 아니라서 보존 기간이 지나도 DROP 되지 않는다. 정상 0. */
        POSE_PARTITION_FUTURE_ROWS("pose_partition_future_rows",
                "SELECT COUNT(*) FROM pose_data PARTITION (pfuture)"),
        /** 보존 기간(이번 달 + 버퍼)보다 오래된 월 파티션 수 — 04:00 DROP 이 안 됐다. */
        POSE_PARTITION_EXPIRED("pose_partition_expired", null),
        /** 이번 달·다음 달 중 월 파티션이 없는 달 수 — 그 달 행은 pfuture 로 간다. 스케줄러는 2개월 앞까지 만들어 두므로 정상 0. */
        POSE_PARTITION_AHEAD_MISSING("pose_partition_ahead_missing", null),
        /**
         * 어제 치 성공 기록이 없는 하루 작업 수 (#1453). 오늘 치는 아직 안 돈 작업이 있어 어제를 본다.
         * 그날이 다 가도록 다시 돌리기({@code DailyJobCatchUp})로도 못 끝낸 것이다. 기록이 처음 생긴 날보다 앞은 세지 않는다.
         */
        DAILY_JOB_MISSED("daily_job_missed",
                "SELECT COUNT(*) FROM (SELECT job_name, MIN(target_date) AS first_date, "
                + "MAX(CASE WHEN status = 'SUCCESS' AND target_date = ? THEN 1 ELSE 0 END) AS done "
                + "FROM job_runs GROUP BY job_name) j WHERE j.first_date <= ? AND j.done = 0");

        final String tag;
        final String sql;

        Rule(String tag, String sql) {
            this.tag = tag;
            this.sql = sql;
        }
    }

    private static final Pattern MONTH_PARTITION = Pattern.compile("^p(\\d{4})_(\\d{2})$");
    private static final String MONTH_PARTITIONS_SQL =
            "SELECT partition_name FROM information_schema.partitions "
            + "WHERE table_schema = DATABASE() AND table_name = 'pose_data' AND partition_name IS NOT NULL";

    private final JdbcTemplate jdbcTemplate;
    private final MeterRegistry registry;
    private final Clock clock;
    private final JobRunRecorder jobRuns;
    /** PoseDataPartitionScheduler 와 같은 설정을 읽는다 — 보존 기준이 둘에서 달라지면 안 된다. */
    private final int retentionBufferMonths;
    /** OutboxRetentionCleaner 와 같은 설정을 읽는다. */
    private final Duration outboxSentKeep;
    private final Duration outboxFailedKeep;
    private final Map<Rule, AtomicLong> last = new EnumMap<>(Rule.class);

    @Autowired
    public DataRuleMonitor(JdbcTemplate jdbcTemplate, MeterRegistry registry,
                           @Value("${pose-data.partition.retention-buffer-months:1}") int retentionBufferMonths,
                           @Value("${outbox.retention.sent-days:7}") long sentDays,
                           @Value("${outbox.retention.failed-days:90}") long failedDays,
                           @Value("${outbox.retention.interval-minutes:60}") long cleanupIntervalMinutes,
                           JobRunRecorder jobRuns) {
        this(jdbcTemplate, registry, Clock.system(SEOUL), retentionBufferMonths,
                Duration.ofDays(sentDays).plusMinutes(cleanupIntervalMinutes),
                Duration.ofDays(failedDays).plusMinutes(cleanupIntervalMinutes), jobRuns);
    }

    DataRuleMonitor(JdbcTemplate jdbcTemplate, MeterRegistry registry, Clock clock, int retentionBufferMonths,
                    Duration outboxSentKeep, Duration outboxFailedKeep, JobRunRecorder jobRuns) {
        this.jobRuns = jobRuns;
        this.outboxSentKeep = outboxSentKeep;
        this.outboxFailedKeep = outboxFailedKeep;
        this.jdbcTemplate = jdbcTemplate;
        this.registry = registry;
        this.clock = clock;
        this.retentionBufferMonths = retentionBufferMonths;
        for (Rule r : Rule.values()) {
            last.put(r, new AtomicLong(0));
        }
    }

    @PostConstruct
    void registerGauges() {
        for (Rule r : Rule.values()) {
            AtomicLong v = last.get(r);
            Gauge.builder(METRIC, v, AtomicLong::get)
                    .description("있으면 안 되는 데이터 상태의 행 수 (하루 1회 갱신, 정상 0) — §4-8")
                    .tag("rule", r.tag)
                    .register(registry);
        }
    }

    /** 매일 04:40 — 파티션 정리(04:00)·고아 집계(04:30) 뒤. 규칙 하나가 실패해도 나머지는 센다. */
    @SchedulerLock(name = "dataRuleMonitor", lockAtMostFor = "PT10M", lockAtLeastFor = "PT1M")
    @Scheduled(cron = DailyJob.Cron.DATA_RULE, zone = "Asia/Seoul")
    public void refresh() {
        try (CorrelationIds.Scope tick = CorrelationIds.startTask("data-rule-check")) {
            jobRuns.record(DailyJob.DATA_RULE, this::checkAll);
        }
    }

    /** @return 위반 합계. 못 센 규칙이 있으면 나머지를 다 센 뒤 예외 — 실행 기록에 실패로 남는다. */
    private long checkAll() {
        long violations = 0;
        int failed = 0;
        for (Rule r : Rule.values()) {
            try {
                long n = count(r);
                last.get(r).set(n);
                violations += n;
                if (n > 0) {
                    log.warn("데이터 규칙 위반 — {} {}건 (§4-8)", r.tag, n);
                }
            } catch (Exception e) {
                // 값은 직전 것을 그대로 둔다 — 0 으로 덮으면 «위반이 풀렸다» 로 보인다.
                log.error("데이터 규칙 점검 실패 — {}", r.tag, e);
                failed++;
            }
        }
        if (failed > 0) {
            throw new IllegalStateException("데이터 규칙 " + failed + "개를 세지 못했다");
        }
        return violations;
    }

    long count(Rule r) {
        LocalDateTime now = LocalDateTime.now(clock);
        YearMonth current = YearMonth.from(now);
        return switch (r) {
            case MEMBER_PURGE_OVERDUE -> query(r, now.minus(PURGE_DEADLINE));
            case STALE_IN_PROGRESS_SESSION -> query(r, now.minus(STALE_SESSION));
            case OUTBOX_PAYLOAD_EMAIL -> query(r, EMAIL_PATTERN);
            case OUTBOX_RETENTION_OVERDUE -> query(r, now.minus(outboxSentKeep), now.minus(outboxFailedKeep));
            case POSE_PARTITION_FUTURE_ROWS -> query(r);
            case DAILY_JOB_MISSED -> query(r, now.toLocalDate().minusDays(1), now.toLocalDate().minusDays(1));
            case POSE_PARTITION_EXPIRED -> {
                YearMonth keepFrom = current.minusMonths(retentionBufferMonths);
                yield monthPartitions().stream().filter(m -> m.isBefore(keepFrom)).count();
            }
            case POSE_PARTITION_AHEAD_MISSING -> {
                Set<YearMonth> have = monthPartitions();
                yield Stream.of(current, current.plusMonths(1)).filter(m -> !have.contains(m)).count();
            }
        };
    }

    private long query(Rule r, Object... args) {
        Long n = jdbcTemplate.queryForObject(r.sql, Long.class, args);
        return n != null ? n : 0L;
    }

    /**
     * pose_data 의 월 파티션(pYYYY_MM). 이름이 패턴 밖이면 셈에서 뺀다 — 스케줄러도 그런 파티션은 건드리지 않는다.
     * 파티션이 하나도 없으면(표가 파티션 표가 아니면) 그 자체가 이상이라 예외로 올린다 — 0 으로 보고하면 «다음 달 파티션 2개 없음» 대신
     * 엉뚱한 값이 된다.
     */
    private Set<YearMonth> monthPartitions() {
        List<String> names = jdbcTemplate.queryForList(MONTH_PARTITIONS_SQL, String.class);
        if (names.isEmpty()) {
            throw new IllegalStateException("pose_data 에 파티션이 없다 — 파티션 표가 아니다");
        }
        Set<YearMonth> months = new HashSet<>();
        for (String name : names) {
            Matcher m = MONTH_PARTITION.matcher(name);
            if (m.matches()) {
                months.add(YearMonth.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))));
            }
        }
        return months;
    }

    long lastValue(Rule r) {
        return last.get(r).get();
    }
}
