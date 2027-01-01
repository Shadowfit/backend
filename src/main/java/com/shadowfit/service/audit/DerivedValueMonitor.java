package com.shadowfit.service.audit;

import com.shadowfit.dto.admin.SessionValueAuditDto;
import com.shadowfit.global.observability.CorrelationIds;
import com.shadowfit.global.observability.DailyJob;
import com.shadowfit.global.observability.DataRuleMonitor;
import com.shadowfit.global.observability.JobRunRecorder;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 매일 최근 값이 원본과 맞는지 센다 (#1410). <b>세기만 하고 고치지 않는다.</b>
 *
 * <p>{@link DataRuleMonitor} 와 같은 게이지에 규칙 이름만 달리해 올린다 — 호스트 스크립트가 그 합을 CloudWatch 로 보내고
 * 0 이 아니면 {@code data-rule-violations} 알람이 간다. 정상이면 둘 다 0 이다.
 *
 * <p>Claude 선택(사용자 미확정): 세션은 오늘과 앞 이틀, 일지는 오늘과 앞 7일. 더 앞은 관리자 화면에서 본다.
 */
@Slf4j
@Component
public class DerivedValueMonitor {

    static final String SESSION_RULE = "session_value_mismatch";
    static final String DAILY_RULE = "daily_log_mismatch";
    private static final int SESSION_DAYS = 2;
    private static final int DAILY_DAYS = 7;

    private final DerivedValueAuditService audit;
    private final DailyLogCheck dailyLogCheck;
    private final JobRunRecorder jobRuns;
    private final Clock clock;
    private final AtomicLong sessions = new AtomicLong();
    private final AtomicLong dailyLogs = new AtomicLong();

    public DerivedValueMonitor(DerivedValueAuditService audit, DailyLogCheck dailyLogCheck, JobRunRecorder jobRuns,
                               Clock clock, MeterRegistry registry) {
        this.audit = audit;
        this.dailyLogCheck = dailyLogCheck;
        this.jobRuns = jobRuns;
        this.clock = clock;
        gauge(registry, SESSION_RULE, sessions);
        gauge(registry, DAILY_RULE, dailyLogs);
    }

    private static void gauge(MeterRegistry registry, String rule, AtomicLong value) {
        Gauge.builder(DataRuleMonitor.METRIC, value, AtomicLong::get)
                .description("있으면 안 되는 데이터 상태의 행 수 (하루 1회 갱신, 정상 0) — §4-8")
                .tag("rule", rule)
                .register(registry);
    }

    @SchedulerLock(name = "derivedValueMonitor", lockAtMostFor = "PT10M", lockAtLeastFor = "PT1M")
    @Scheduled(cron = DailyJob.Cron.DERIVED_VALUE, zone = "Asia/Seoul")
    public void refresh() {
        try (CorrelationIds.Scope tick = CorrelationIds.startTask("derived-value-check")) {
            jobRuns.record(DailyJob.DERIVED_VALUE, this::count);
        }
    }

    private long count() {
        LocalDate today = LocalDate.now(clock);
        // 일지를 먼저 센다 — 한 문장이라 짧고, 세션 쪽이 실패해도 값이 남는다.
        publish(DAILY_RULE, dailyLogs, dailyLogCheck.count(today.minusDays(DAILY_DAYS), today.plusDays(1)));

        long found = 0;
        Long after = 0L;
        while (after != null) {
            SessionValueAuditDto page = audit.auditSessions(today.minusDays(SESSION_DAYS), after, DerivedValueAuditService.MAX_LIMIT);
            found += page.diffs().size();
            after = page.nextAfterId();
        }
        publish(SESSION_RULE, sessions, found);
        return dailyLogs.get() + found;
    }

    private static void publish(String rule, AtomicLong gauge, long n) {
        gauge.set(n);
        if (n > 0) {
            log.warn("데이터 규칙 위반 — {} {}건 (§4-8)", rule, n);
        }
    }
}
