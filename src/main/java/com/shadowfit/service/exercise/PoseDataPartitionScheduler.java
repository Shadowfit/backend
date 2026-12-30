package com.shadowfit.service.exercise;

import com.shadowfit.global.observability.CorrelationIds;
import com.shadowfit.global.observability.DailyJob;
import com.shadowfit.global.observability.JobRunRecorder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * pose_data TTL 자동 만료 — 월별 RANGE 파티션(V1__baseline.sql)에서 보존 기간이 지난 과거
 * 파티션을 DROP PARTITION으로 폐기하고(DELETE 대비 ~625배, realmysql-experiments.md §4②d),
 * pfuture가 실데이터를 떠안지 않도록 미래 파티션을 미리 만들어둔다.
 *
 * [보존 정책] (report-read-path.md §9-B, 2026-07-24 확정)
 * - 이번 달(쓰기 중) + 바로 지난 {@code retentionBufferMonths}개월(버퍼)만 남기고 그 이전은 드롭.
 *   precompute-on-write(SessionService.applyComplete)로 worst 구간이 이미 reports에 저장되므로
 *   pose_data 원본은 그 이후 버퍼일 뿐 — db-deep-dive.md §D.
 * - 아카이빙 없음(완전 폐기). S3 이전은 개인정보보호법 제21조 "지체없이 파기" 취지에 안 맞아 제외.
 * - 안전마진: pfuture는 쿼리 단계에서부터 제외, 나머지도 이름이 pYYYY_MM 패턴과 정확히 일치할 때만
 *   드롭 후보로 인정 — 파싱 실패한 파티션은 건드리지 않고 경고만 남김.
 */
@Slf4j
@Service
public class PoseDataPartitionScheduler {

    private static final String TABLE_NAME = "pose_data";
    private static final Pattern PARTITION_NAME_PATTERN = Pattern.compile("^p(\\d{4})_(\\d{2})$");
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter PARTITION_BOUND_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd 00:00:00");

    private final JdbcTemplate jdbcTemplate;
    private final int retentionBufferMonths;
    private final int lookaheadMonths;
    private final JobRunRecorder jobRuns;

    public PoseDataPartitionScheduler(JdbcTemplate jdbcTemplate,
                                       @Value("${pose-data.partition.retention-buffer-months:1}") int retentionBufferMonths,
                                       @Value("${pose-data.partition.lookahead-months:2}") int lookaheadMonths,
                                       JobRunRecorder jobRuns) {
        // 0 이면 지난달, 음수면 이번 달 좌표까지 지운다. 되돌릴 수 없어 SettingsStartupCheck 와 별도로 여기서도 막는다.
        if (retentionBufferMonths < 1) {
            throw new IllegalArgumentException(
                    "pose-data.partition.retention-buffer-months 는 1 이상이어야 한다: " + retentionBufferMonths);
        }
        this.jdbcTemplate = jdbcTemplate;
        this.retentionBufferMonths = retentionBufferMonths;
        this.lookaheadMonths = lookaheadMonths;
        this.jobRuns = jobRuns;
    }

    // 월 단위 하우스키핑이라 매일 1회면 충분 — SessionTimeoutScheduler(1분 주기, 분 단위 사용자 영향)와
    // 달리 급하지 않고, 실제 파티션 목록을 매번 다시 조회해 판단하므로 어느 날 실행되든 멱등적으로 안전.
    // 서버가 둘 이상이어도 한 곳에서만 돈다(문서 38 D7, SchedulerLockConfig). DDL 이 두 서버에서 겹치면 한쪽이 실패한다.
    @SchedulerLock(name = "poseDataPartition", lockAtMostFor = "PT30M", lockAtLeastFor = "PT1M")
    @Scheduled(cron = DailyJob.Cron.POSE_DATA_PARTITION)
    public void checkAndMaintainPartitions() {
        // 요청 원점이 없는 흐름이라 실행 1회를 하나의 cid 로 묶는다 — DROP PARTITION 처럼 되돌릴 수
        // 없는 작업은 "어느 실행이 무엇을 지웠는지"가 사후 추적의 전부다.
        // (스코프를 바깥에 둬야 기록기가 남기는 실패 로그도 cid 를 갖는다.)
        try (CorrelationIds.Scope tick = CorrelationIds.startTask("partition-maintenance")) {
            jobRuns.record(DailyJob.POSE_DATA_PARTITION, this::maintainPartitions);
        }
    }

    /** @return 지우거나 만든 파티션 수 */
    private long maintainPartitions() {
        YearMonth currentMonth = YearMonth.now(SEOUL);
        List<PartitionInfo> partitions = fetchNamedPartitions();

        return dropExpiredPartitions(partitions, currentMonth) + ensureFuturePartitions(partitions, currentMonth);
    }

    // package-private: 테스트가 jdbcTemplate 없이 순수 결정 로직(뭘 드롭/생성할지)만 검증할 수 있게.
    int dropExpiredPartitions(List<PartitionInfo> partitions, YearMonth currentMonth) {
        // 이번 달 + retentionBufferMonths 개월까지는 보존. 그보다 엄격히 이전인 월만 드롭 대상.
        YearMonth keepFrom = currentMonth.minusMonths(retentionBufferMonths);

        int dropped = 0;
        for (PartitionInfo partition : partitions) {
            if (!partition.month().isBefore(keepFrom)) {
                continue; // 보존 대상 — 이번 달 또는 버퍼 월
            }
            log.warn("pose_data 파티션 만료 — {} 드롭 (예상 행수: {}, 보존기준: {} 이전)",
                    partition.name(), partition.approxRows(), keepFrom);
            jdbcTemplate.execute("ALTER TABLE " + TABLE_NAME + " DROP PARTITION " + partition.name());
            dropped++;
        }
        return dropped;
    }

    int ensureFuturePartitions(List<PartitionInfo> partitions, YearMonth currentMonth) {
        YearMonth lastNamedMonth = partitions.stream()
                .map(PartitionInfo::month)
                .max(YearMonth::compareTo)
                .orElse(currentMonth.minusMonths(1));
        YearMonth targetMonth = currentMonth.plusMonths(lookaheadMonths);

        if (!lastNamedMonth.isBefore(targetMonth)) {
            return 0; // 이미 충분히 미래까지 실명 파티션이 있음 — pfuture는 비어있는 상태 유지
        }

        StringBuilder sql = new StringBuilder("ALTER TABLE ").append(TABLE_NAME)
                .append(" REORGANIZE PARTITION pfuture INTO (");
        int added = 0;
        for (YearMonth cursor = lastNamedMonth.plusMonths(1); !cursor.isAfter(targetMonth); cursor = cursor.plusMonths(1)) {
            LocalDate upperBound = cursor.plusMonths(1).atDay(1);
            sql.append("PARTITION ").append(partitionName(cursor))
                    .append(" VALUES LESS THAN (UNIX_TIMESTAMP('")
                    .append(upperBound.format(PARTITION_BOUND_FORMAT))
                    .append("')), ");
            added++;
        }
        sql.append("PARTITION pfuture VALUES LESS THAN MAXVALUE)");

        log.info("pose_data 미래 파티션 확장 — {} 까지: {}", targetMonth, sql);
        jdbcTemplate.execute(sql.toString());
        return added;
    }

    private List<PartitionInfo> fetchNamedPartitions() {
        return jdbcTemplate.query(
                "SELECT partition_name, table_rows FROM information_schema.partitions " +
                "WHERE table_schema = DATABASE() AND table_name = ? AND partition_name IS NOT NULL " +
                "AND partition_name <> 'pfuture'",
                (rs, rowNum) -> {
                    String name = rs.getString("partition_name");
                    long rows = rs.getLong("table_rows");
                    return parsePartition(name, rows);
                },
                TABLE_NAME
        ).stream().filter(Objects::nonNull).toList();
    }

    private PartitionInfo parsePartition(String name, long approxRows) {
        Matcher m = PARTITION_NAME_PATTERN.matcher(name);
        if (!m.matches()) {
            log.warn("pose_data 파티션 이름이 예상 패턴(pYYYY_MM)과 다름 — 안전을 위해 유지보수 대상에서 제외: {}", name);
            return null;
        }
        try {
            YearMonth month = YearMonth.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)));
            return new PartitionInfo(name, month, approxRows);
        } catch (java.time.DateTimeException e) {
            // 패턴은 맞지만 월 값이 유효 범위(01~12) 밖인 경우(예: p2026_13) — 스케줄러 전체가
            // 죽지 않도록 패턴 불일치와 동일하게 유지보수 대상에서만 제외
            log.warn("pose_data 파티션 이름의 월 값이 유효하지 않음 — 유지보수 대상에서 제외: {}", name, e);
            return null;
        }
    }

    private String partitionName(YearMonth month) {
        return String.format("p%04d_%02d", month.getYear(), month.getMonthValue());
    }

    record PartitionInfo(String name, YearMonth month, long approxRows) {}
}
