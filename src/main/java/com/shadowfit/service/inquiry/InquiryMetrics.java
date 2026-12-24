package com.shadowfit.service.inquiry;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 답변을 기다리는 문의(문서 42) — 신고 알람({@code ModerationMetrics})과 같은 경로로 운영자에게 알린다.
 *
 * <ul>
 *   <li>{@code shadowfit.inquiry.pending} — 답변 대기 수. 호스트 스크립트(infra/host/alarm/publish-outbox-failed.sh)가 직전 값과의
 *       증가분을 {@code InquiryPendingNew} 로 올리고 알람은 거기에 건다. 1분 사이에 답변 한 건과 새 문의 한 건이 겹치면
 *       증가분이 0 이라 그 한 건은 놓친다 — 아래 값이 뒤에서 받친다.</li>
 *   <li>{@code shadowfit.inquiry.oldest_pending_minutes} — 가장 오래 기다린 문의의 경과 분(없으면 0).</li>
 * </ul>
 *
 * <p>스크레이프 때마다 쿼리 둘({@code ix_inquiries_answered}). 문의 내용이나 회원 정보는 지표에 싣지 않는다.
 */
@Component
public class InquiryMetrics {

    static final String PENDING = "shadowfit.inquiry.pending";
    static final String OLDEST_PENDING_MINUTES = "shadowfit.inquiry.oldest_pending_minutes";

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public InquiryMetrics(MeterRegistry registry, JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
        Gauge.builder(PENDING, this, InquiryMetrics::pending)
                .description("답변을 기다리는 1:1 문의 수")
                .register(registry);
        Gauge.builder(OLDEST_PENDING_MINUTES, this, InquiryMetrics::oldestPendingMinutes)
                .description("가장 오래 기다린 문의의 경과 분(없으면 0)")
                .register(registry);
    }

    double pending() {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM inquiries WHERE answered_at IS NULL", Long.class);
        return n == null ? 0 : n;
    }

    double oldestPendingMinutes() {
        Timestamp oldest = jdbc.queryForObject("SELECT MIN(created_at) FROM inquiries WHERE answered_at IS NULL", Timestamp.class);
        return oldest == null ? 0 : Math.max(0, Duration.between(oldest.toLocalDateTime(), LocalDateTime.now(clock)).toMinutes());
    }
}
