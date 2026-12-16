package com.shadowfit.service.moderation;

import com.shadowfit.model.moderation.ReportTargetType;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.Clock;

/**
 * 검수 지표(문서 40 R7). 알람은 outbox FAILED 와 같은 경로(호스트 스크립트 → CloudWatch → SNS → 웹훅)로 건다.
 *
 * <ul>
 *   <li>{@code shadowfit.moderation.pending} — 검토 대기 대상 수: 자동 숨김(HIDDEN)된 글·응원 + 검토 전 신고가 있는 회원.
 *       호스트 스크립트가 직전 값과의 증가분({@code ModerationPendingNew})으로 알람을 건다 — 수준값에 걸면 이미 ALARM 인 동안
 *       두 번째 건을 못 알린다(OutboxFailed 와 같은 이유).</li>
 *   <li>{@code shadowfit.moderation.oldest_pending_minutes} — 그 중 가장 오래 기다린 건의 첫 신고부터 경과 분. 12시간을 넘으면
 *       한 번 더 울린다(24시간 대응 약속을 놓치기 전에).</li>
 *   <li>{@code shadowfit.moderation.reports}·{@code shadowfit.moderation.auto_hidden} — 카운터, tag type.</li>
 * </ul>
 *
 * <p>게이지는 스크레이프 때마다 집계 쿼리를 한 번 돈다(1분 주기, 인덱스 {@code ix_content_reports_status}). 값이 작은 테이블이다.
 */
@Component
public class ModerationMetrics {

    static final String PENDING = "shadowfit.moderation.pending";
    static final String OLDEST_PENDING_MINUTES = "shadowfit.moderation.oldest_pending_minutes";

    private static final String PENDING_SQL = """
            SELECT (SELECT COUNT(*) FROM group_events WHERE moderation_status = 'HIDDEN')
                 + (SELECT COUNT(*) FROM event_cheers WHERE moderation_status = 'HIDDEN')
                 + (SELECT COUNT(DISTINCT target_id) FROM content_reports WHERE target_type = 'MEMBER' AND status = 'OPEN')""";

    private static final String OLDEST_SQL = """
            SELECT MIN(r.created_at) FROM content_reports r
             WHERE r.status = 'OPEN' AND (
                   r.target_type = 'MEMBER'
                OR (r.target_type = 'FEED_POST' AND EXISTS (SELECT 1 FROM group_events e WHERE e.id = r.target_id AND e.moderation_status = 'HIDDEN'))
                OR (r.target_type = 'CHEER' AND EXISTS (SELECT 1 FROM event_cheers c WHERE c.id = r.target_id AND c.moderation_status = 'HIDDEN')))""";

    private final MeterRegistry registry;
    private final JdbcTemplate jdbc;
    private final Clock clock; // 대기 시간 계산의 «지금» — ClockConfig 빈(#640)

    public ModerationMetrics(MeterRegistry registry, JdbcTemplate jdbc, Clock clock) {
        this.clock = clock;
        this.registry = registry;
        this.jdbc = jdbc;
        Gauge.builder(PENDING, this, ModerationMetrics::pending)
                .description("검토 대기 신고 대상 수(자동 숨김된 글·응원 + 검토 전 회원 신고)")
                .register(registry);
        Gauge.builder(OLDEST_PENDING_MINUTES, this, ModerationMetrics::oldestPendingMinutes)
                .description("가장 오래 기다린 검토 대기 건의 첫 신고부터 경과 분(없으면 0)")
                .register(registry);
    }

    public void reported(ReportTargetType type) {
        Counter.builder("shadowfit.moderation.reports").tag("type", type.name()).register(registry).increment();
    }

    public void autoHidden(ReportTargetType type) {
        Counter.builder("shadowfit.moderation.auto_hidden").tag("type", type.name()).register(registry).increment();
    }

    double pending() {
        Long n = jdbc.queryForObject(PENDING_SQL, Long.class);
        return n == null ? 0 : n;
    }

    double oldestPendingMinutes() {
        Timestamp oldest = jdbc.queryForObject(OLDEST_SQL, Timestamp.class);
        if (oldest == null) {
            return 0;
        }
        return Math.max(0, Duration.between(oldest.toLocalDateTime(), LocalDateTime.now(clock)).toMinutes());
    }
}
