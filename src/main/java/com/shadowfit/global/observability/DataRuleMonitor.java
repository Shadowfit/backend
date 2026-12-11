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

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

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
 */
@Slf4j
@Service
public class DataRuleMonitor {

    static final String METRIC = "shadowfit.data.rule.violations";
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
                "SELECT COUNT(*) FROM outbox_events WHERE REGEXP_LIKE(payload, ?)");

        final String tag;
        final String sql;

        Rule(String tag, String sql) {
            this.tag = tag;
            this.sql = sql;
        }
    }

    private final JdbcTemplate jdbcTemplate;
    private final MeterRegistry registry;
    private final Clock clock;
    private final Map<Rule, AtomicLong> last = new EnumMap<>(Rule.class);

    @Autowired
    public DataRuleMonitor(JdbcTemplate jdbcTemplate, MeterRegistry registry) {
        this(jdbcTemplate, registry, Clock.system(SEOUL));
    }

    DataRuleMonitor(JdbcTemplate jdbcTemplate, MeterRegistry registry, Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.registry = registry;
        this.clock = clock;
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
    @Scheduled(cron = "${data-rule-monitor.cron:0 40 4 * * *}", zone = "Asia/Seoul")
    public void refresh() {
        try (CorrelationIds.Scope tick = CorrelationIds.startTask("data-rule-check")) {
            for (Rule r : Rule.values()) {
                try {
                    long n = count(r);
                    last.get(r).set(n);
                    if (n > 0) {
                        log.warn("데이터 규칙 위반 — {} {}건 (§4-8)", r.tag, n);
                    }
                } catch (Exception e) {
                    // 값은 직전 것을 그대로 둔다 — 0 으로 덮으면 «위반이 풀렸다» 로 보인다.
                    log.error("데이터 규칙 점검 실패 — {}", r.tag, e);
                }
            }
        }
    }

    long count(Rule r) {
        LocalDateTime now = LocalDateTime.now(clock);
        Object arg = switch (r) {
            case MEMBER_PURGE_OVERDUE -> now.minus(PURGE_DEADLINE);
            case STALE_IN_PROGRESS_SESSION -> now.minus(STALE_SESSION);
            case OUTBOX_PAYLOAD_EMAIL -> EMAIL_PATTERN;
        };
        Long n = jdbcTemplate.queryForObject(r.sql, Long.class, arg);
        return n != null ? n : 0L;
    }

    long lastValue(Rule r) {
        return last.get(r).get();
    }
}
