package com.shadowfit.global.observability;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 스쿼트 판정이 갑자기 달라졌는지 매일 본다 (#1429, docs/decisions/judgement-drift.md).
 *
 * <p>서버가 멀쩡해도 앱이나 관절 모델, 판정 규칙이 바뀌어 횟수가 안 세질 수 있다. 최근 7일을 그 앞 28일과 비교해
 * 크게 달라진 신호를 1 로 낸다. 호스트 스크립트(publish-outbox-failed.sh)가 합계를 CloudWatch {@code JudgementDrift} 로 올린다.
 *
 * <p><b>정확도가 아니다.</b> 정답을 모르므로 «달라졌다» 만 안다. 회원 구성이 바뀌어도 울린다.
 *
 * <p>한 회원이 여러 번 운동해도 한 사람으로 센다. 회원별 평균을 먼저 내고 그 평균들의 흩어짐과 비교하므로, 평소 흔들리는
 * 폭이 기준에 들어간다. 관절 모델별로도 따로 본다 — 한 모델만 망가지면 전체 평균에 묻힌다.
 *
 * <p>기준값은 {@code ai-server/tests/judgement_drift.py} 와 같아야 한다. 거기서 망가뜨린 좌표로 재고 골랐다.
 */
@Slf4j
@Service
public class JudgementDriftMonitor {

    static final String METRIC = "shadowfit.judgement.drift";
    static final String ALL = "all";
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    static final int RECENT_DAYS = 7;
    static final int BASE_DAYS = 28;
    /** 두 기간 모두 회원이 이만큼 있어야 비교한다. */
    static final int MIN_MEMBERS = 20;
    /** 차이가 표준오차의 몇 배여야 하는가. */
    static final double Z = 3.0;

    /** 세션 하나에서 읽는 값. {@code minChange} 보다 적게 달라지면 확실해도 알리지 않는다. */
    enum Signal {
        ZERO_REPS("zero_reps", 0.10, false),
        REJECTED("rejected", 0.10, false),
        UNJUDGED("unjudged", 0.10, false),
        /** 기준 평균에 대한 비율로 본다. */
        REPS("reps", 0.20, true),
        SCORE("score", 5.0, false);

        final String tag;
        final double minChange;
        final boolean relative;

        Signal(String tag, double minChange, boolean relative) {
            this.tag = tag;
            this.minChange = minChange;
            this.relative = relative;
        }
    }

    /** 완료 통보 없이 끝난 세션은 AI 가 죽은 것이라 다른 알람이 맡는다. */
    private static final String SESSIONS_SQL =
            "SELECT s.member_id, s.start_time, s.total_reps, s.avg_sync_rate, s.pose_model, s.judgement_rule, "
            + "d.ai_frames_received, d.ai_frames_judged, "
            + "(SELECT COUNT(*) FROM exercise_rejected_attempts r WHERE r.session_id = s.id) AS rejected "
            + "FROM exercise_sessions s JOIN exercises e ON e.id = s.exercise_id "
            + "LEFT JOIN session_delivery d ON d.session_id = s.id "
            + "WHERE e.code = 'SQUAT' AND s.status = 'COMPLETED' AND s.completed_without_ai = 0 "
            + "AND s.start_time >= ? AND s.start_time < ?";

    private final JdbcTemplate jdbcTemplate;
    private final MeterRegistry registry;
    private final Clock clock;
    private final JobRunRecorder jobRuns;
    private final Map<Signal, AtomicLong> last = new EnumMap<>(Signal.class);

    @Autowired
    public JudgementDriftMonitor(JdbcTemplate jdbcTemplate, MeterRegistry registry, JobRunRecorder jobRuns) {
        this(jdbcTemplate, registry, Clock.system(SEOUL), jobRuns);
    }

    JudgementDriftMonitor(JdbcTemplate jdbcTemplate, MeterRegistry registry, Clock clock, JobRunRecorder jobRuns) {
        this.jdbcTemplate = jdbcTemplate;
        this.registry = registry;
        this.clock = clock;
        this.jobRuns = jobRuns;
        for (Signal s : Signal.values()) {
            last.put(s, new AtomicLong(0));
        }
    }

    @PostConstruct
    void registerGauges() {
        last.forEach((signal, value) -> Gauge.builder(METRIC, value, AtomicLong::get)
                .description("최근 7일의 스쿼트 판정이 그 앞 28일과 크게 달라진 묶음 수 (하루 1회 갱신, 정상 0) — #1429")
                .tag("signal", signal.tag)
                .register(registry));
    }

    @SchedulerLock(name = "judgementDriftMonitor", lockAtMostFor = "PT10M", lockAtLeastFor = "PT1M")
    @Scheduled(cron = DailyJob.Cron.JUDGEMENT_DRIFT, zone = "Asia/Seoul")
    public void refresh() {
        try (CorrelationIds.Scope tick = CorrelationIds.startTask("judgement-drift-check")) {
            jobRuns.record(DailyJob.JUDGEMENT_DRIFT, this::checkAll);
        }
    }

    private long checkAll() {
        LocalDateTime today = LocalDate.now(clock).atStartOfDay();
        LocalDateTime split = today.minusDays(RECENT_DAYS);
        Map<String, Group> groups = new HashMap<>();
        jdbcTemplate.query(SESSIONS_SQL, rs -> {
            boolean recent = !rs.getTimestamp("start_time").toLocalDateTime().isBefore(split);
            String model = rs.getString("pose_model");
            for (String name : model == null ? List.of(ALL) : List.of(ALL, model)) {
                groups.computeIfAbsent(name, k -> new Group()).add(rs, recent);
            }
        }, split.minusDays(BASE_DAYS), today);

        Map<Signal, Long> found = new EnumMap<>(Signal.class);
        groups.forEach((name, group) -> {
            for (Signal s : Signal.values()) {
                Change c = Change.between(group.recent.means(s), group.base.means(s));
                if (c.drifted(s)) {
                    found.merge(s, 1L, Long::sum);
                    log.warn("판정이 달라졌다 — {} · {}: {} → {} (회원 {} → {}명, 규칙 {} → {}) (#1429)", s.tag, name,
                            round(c.before), round(c.now), c.membersBefore, c.membersNow, group.base.rules, group.recent.rules);
                }
            }
        });
        last.forEach((signal, value) -> value.set(found.getOrDefault(signal, 0L)));
        return found.values().stream().mapToLong(Long::longValue).sum();
    }

    private static double round(double v) {
        return Math.round(v * 100) / 100.0;
    }

    /** 한 묶음(전체 또는 관절 모델 하나)의 두 기간. */
    private static final class Group {
        final Period recent = new Period();
        final Period base = new Period();

        void add(ResultSet rs, boolean isRecent) throws SQLException {
            (isRecent ? recent : base).add(rs);
        }
    }

    private static final class Period {
        /** 신호 → 회원 → {합, 개수} */
        final Map<Signal, Map<Long, double[]>> sums = new EnumMap<>(Signal.class);
        final TreeSet<String> rules = new TreeSet<>();

        void add(ResultSet rs) throws SQLException {
            long member = rs.getLong("member_id");
            int reps = rs.getInt("total_reps");
            int tried = reps + rs.getInt("rejected");
            put(Signal.ZERO_REPS, member, reps == 0 ? 1 : 0);
            put(Signal.REPS, member, reps);
            if (tried > 0) {
                put(Signal.REJECTED, member, (double) (tried - reps) / tried);
                double score = rs.getDouble("avg_sync_rate");
                if (!rs.wasNull()) {
                    put(Signal.SCORE, member, score);
                }
            }
            int received = rs.getInt("ai_frames_received"); // 모르면 0
            if (received > 0) {
                put(Signal.UNJUDGED, member, 1 - (double) rs.getInt("ai_frames_judged") / received);
            }
            String rule = rs.getString("judgement_rule");
            rules.add(rule == null ? "모름" : rule);
        }

        private void put(Signal s, long member, double value) {
            double[] sum = sums.computeIfAbsent(s, k -> new HashMap<>()).computeIfAbsent(member, k -> new double[2]);
            sum[0] += value;
            sum[1]++;
        }

        List<Double> means(Signal s) {
            List<Double> means = new ArrayList<>();
            sums.getOrDefault(s, Map.of()).values().forEach(v -> means.add(v[0] / v[1]));
            return means;
        }
    }

    record Change(double before, double now, int membersBefore, int membersNow, double error) {

        static Change between(List<Double> recent, List<Double> base) {
            double now = mean(recent);
            double before = mean(base);
            return new Change(before, now, base.size(), recent.size(), Math.sqrt(spread(recent, now) + spread(base, before)));
        }

        boolean drifted(Signal s) {
            if (Math.min(membersBefore, membersNow) < MIN_MEMBERS) {
                return false;
            }
            double change = Math.abs(now - before);
            return change >= s.minChange * (s.relative ? Math.abs(before) : 1) && change >= Z * error;
        }

        private static double mean(List<Double> v) {
            return v.stream().mapToDouble(Double::doubleValue).average().orElse(0);
        }

        /** 평균의 분산. */
        private static double spread(List<Double> v, double mean) {
            int n = v.size();
            return n < 2 ? 0 : v.stream().mapToDouble(x -> (x - mean) * (x - mean)).sum() / (n - 1) / n;
        }
    }
}
