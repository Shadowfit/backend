package com.shadowfit.service.inquiry;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("답변을 기다리는 문의 지표 (문서 42)")
class InquiryMetricsTest {

    @Test
    @DisplayName("답변 안 한 것만 세고, 그중 가장 오래된 것의 경과 분을 낸다. 없으면 둘 다 0")
    void pendingAndOldest() {
        ZoneId seoul = ZoneId.of("Asia/Seoul");
        LocalDateTime now = LocalDateTime.of(2026, 12, 24, 12, 0);
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:inquiry-" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", ""));
        jdbc.execute("CREATE TABLE inquiries (created_at DATETIME, answered_at DATETIME)");
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        new InquiryMetrics(registry, jdbc, Clock.fixed(now.atZone(seoul).toInstant(), seoul));
        assertGauges(registry, 0, 0);

        jdbc.update("INSERT INTO inquiries VALUES (?, ?)", now.minusDays(3), now.minusDays(2));
        jdbc.update("INSERT INTO inquiries VALUES (?, NULL)", now.minusMinutes(90));
        jdbc.update("INSERT INTO inquiries VALUES (?, NULL)", now.minusMinutes(5));
        assertGauges(registry, 2, 90);

        jdbc.update("UPDATE inquiries SET answered_at = ? WHERE answered_at IS NULL", now);
        assertGauges(registry, 0, 0);
    }

    private static void assertGauges(SimpleMeterRegistry registry, double pending, double oldest) {
        assertThat(registry.get(InquiryMetrics.PENDING).gauge().value()).isEqualTo(pending);
        assertThat(registry.get(InquiryMetrics.OLDEST_PENDING_MINUTES).gauge().value()).isEqualTo(oldest);
    }
}
