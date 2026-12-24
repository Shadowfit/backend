package com.shadowfit.service.exercise;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 기준 영상 처리가 끝나지 않은 종목 수 — {@code shadowfit.reference.unfinished} (자동화 후보 §3-2).
 *
 * <p>FAILED, 또는 {@link #STUCK} 넘게 EXTRACTING(= AI 가 콜백을 끝내 안 보냄). 전에는 관리자가 화면을 열어야만 알았다.
 * 호스트 스크립트(infra/host/alarm/publish-outbox-failed.sh)가 직전 값과의 증가분을 {@code ReferenceUnfinishedNew} 로 올린다 —
 * FAILED 는 다시 올릴 때까지 남으므로 수준값에 알람을 걸면 두 번째 실패를 못 알린다.
 *
 * <p>스크레이프 때마다 쿼리 한 번. exercises 는 수십 행이다.
 */
@Component
public class ReferenceExtractionMetrics {

    static final String UNFINISHED = "shadowfit.reference.unfinished";
    /** 후보 문서 §3-2 의 «한 시간 넘게 EXTRACTING». */
    static final Duration STUCK = Duration.ofHours(1);

    private static final String SQL = "SELECT COUNT(*) FROM exercises WHERE reference_extraction_status = 'FAILED' "
            + "OR (reference_extraction_status = 'EXTRACTING' AND reference_extraction_at < ?)";

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public ReferenceExtractionMetrics(MeterRegistry registry, JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
        Gauge.builder(UNFINISHED, this, ReferenceExtractionMetrics::unfinished)
                .description("기준 영상 처리가 실패했거나 1시간 넘게 멈춘 종목 수")
                .register(registry);
    }

    double unfinished() {
        Long n = jdbc.queryForObject(SQL, Long.class, LocalDateTime.now(clock).minus(STUCK));
        return n == null ? 0 : n;
    }
}
