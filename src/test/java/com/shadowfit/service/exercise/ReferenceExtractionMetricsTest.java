package com.shadowfit.service.exercise;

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

@DisplayName("끝나지 않은 기준 영상 처리 수 (§3-2)")
class ReferenceExtractionMetricsTest {

    @Test
    @DisplayName("FAILED 와 1시간 넘은 EXTRACTING 만 센다")
    void countsFailedAndStuck() {
        ZoneId seoul = ZoneId.of("Asia/Seoul");
        LocalDateTime now = LocalDateTime.of(2026, 12, 24, 12, 0);
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:ref-" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", ""));
        jdbc.execute("CREATE TABLE exercises (reference_extraction_status VARCHAR(16), reference_extraction_at DATETIME)");
        String insert = "INSERT INTO exercises VALUES (?, ?)";
        jdbc.update("INSERT INTO exercises VALUES (NULL, NULL)");
        jdbc.update(insert, "READY", now.minusDays(9));
        jdbc.update(insert, "EXTRACTING", now.minusMinutes(59));
        jdbc.update(insert, "EXTRACTING", now.minusMinutes(61));
        jdbc.update(insert, "FAILED", now.minusMinutes(1));
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        new ReferenceExtractionMetrics(registry, jdbc, Clock.fixed(now.atZone(seoul).toInstant(), seoul));

        assertThat(registry.get(ReferenceExtractionMetrics.UNFINISHED).gauge().value()).isEqualTo(2);
    }
}
