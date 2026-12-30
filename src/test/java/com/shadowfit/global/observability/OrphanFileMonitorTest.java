package com.shadowfit.global.observability;

import com.shadowfit.support.JobRunRecorders;
import com.shadowfit.service.photo.FeedPhotoBucket;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("디스크 파일과 DB 참조 비교 (§2-2)")
class OrphanFileMonitorTest {

    private static final Instant NOW = Instant.parse("2026-12-24T19:50:00Z");

    @TempDir
    Path dir;
    private JdbcTemplate jdbc;
    private SimpleMeterRegistry registry;
    private OrphanFileMonitor monitor;

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:orphan-" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", ""));
        jdbc.execute("CREATE TABLE group_events (id BIGINT AUTO_INCREMENT PRIMARY KEY, payload VARCHAR(2000))");
        jdbc.execute("CREATE TABLE exercises (id BIGINT AUTO_INCREMENT PRIMARY KEY, reference_video_path VARCHAR(500))");
        registry = new SimpleMeterRegistry();
        monitor = new OrphanFileMonitor(jdbc, registry, Clock.fixed(NOW, ZoneOffset.UTC),
                dir.resolve("photos").toString(), dir.resolve("videos").toString(), (FeedPhotoBucket) null, JobRunRecorders.NONE);
    }

    private String file(String relative, Duration age) throws IOException {
        Path p = dir.resolve(relative);
        Files.createDirectories(p.getParent());
        Files.write(p, new byte[]{1});
        Files.setLastModifiedTime(p, FileTime.from(NOW.minus(age)));
        return relative.substring(relative.indexOf('/') + 1);
    }

    private double gauge(String kind, String store) {
        return registry.get("shadowfit.files." + kind).tag("store", store).gauge().value();
    }

    @Test
    @DisplayName("행 없는 오래된 파일만 센다 — 참조 있는 것·막 올린 것·다른 이름은 아니다. 파일은 지우지 않는다")
    void feedPhotos() throws IOException {
        String used = file("photos/" + UUID.randomUUID() + ".jpg", Duration.ofDays(3));
        String orphan = file("photos/" + UUID.randomUUID() + ".png", Duration.ofDays(3));
        file("photos/" + UUID.randomUUID() + ".webp", Duration.ofHours(1));
        file("photos/.gitkeep", Duration.ofDays(3));
        jdbc.update("INSERT INTO group_events (payload) VALUES (?)", "{\"caption\":\"a\",\"photoUrl\":\"/feed-photos/" + used + "\"}");
        jdbc.update("INSERT INTO group_events (payload) VALUES (?)", "{\"photoUrl\":\"/feed-photos/" + UUID.randomUUID() + ".jpg\"}");
        jdbc.update("INSERT INTO group_events (payload) VALUES (?)", "{\"photoUrl\":null}");

        monitor.refresh();

        assertThat(gauge("orphan", "feed_photo")).isEqualTo(1);
        assertThat(gauge("missing", "feed_photo")).isEqualTo(1);
        assertThat(dir.resolve("photos").resolve(orphan)).exists();
    }

    @Test
    @DisplayName("S3 에 있는 사진은 «파일 없음» 이 아니고, 행 없는 S3 사진은 고아로 센다")
    void feedPhotosInBucket() {
        String used = UUID.randomUUID() + ".jpg";
        String late = UUID.randomUUID() + ".jpg";
        FeedPhotoBucket bucket = mock(FeedPhotoBucket.class);
        when(bucket.list()).thenReturn(Map.of(used, NOW.minus(Duration.ofDays(3)),
                UUID.randomUUID() + ".png", NOW.minus(Duration.ofDays(3)),
                UUID.randomUUID() + ".webp", NOW.minus(Duration.ofHours(1))));
        when(bucket.exists(late)).thenReturn(true); // 목록을 읽은 뒤 올라온 사진
        for (String name : new String[]{used, late, UUID.randomUUID() + ".jpg"}) {
            jdbc.update("INSERT INTO group_events (payload) VALUES (?)", "{\"photoUrl\":\"/feed-photos/" + name + "\"}");
        }
        registry = new SimpleMeterRegistry();
        monitor = new OrphanFileMonitor(jdbc, registry, Clock.fixed(NOW, ZoneOffset.UTC),
                dir.resolve("photos").toString(), dir.resolve("videos").toString(), bucket, JobRunRecorders.NONE);

        monitor.refresh();

        assertThat(gauge("orphan", "feed_photo")).isEqualTo(1);
        assertThat(gauge("missing", "feed_photo")).isEqualTo(1);
    }

    @Test
    @DisplayName("기준 영상 — 종목 폴더 아래까지 본다")
    void referenceVideos() throws IOException {
        String used = file("videos/1/" + UUID.randomUUID() + ".mp4", Duration.ofDays(3));
        file("videos/1/" + UUID.randomUUID() + ".mp4", Duration.ofDays(3));
        jdbc.update("INSERT INTO exercises (reference_video_path) VALUES (?)", used);
        jdbc.update("INSERT INTO exercises (reference_video_path) VALUES (NULL)");

        monitor.refresh();

        assertThat(gauge("orphan", "reference_video")).isEqualTo(1);
        assertThat(gauge("missing", "reference_video")).isZero();
    }

    @Test
    @DisplayName("폴더가 없으면 0, 점검이 실패하면 직전 값을 지킨다")
    void keepsLastValueOnFailure() throws IOException {
        monitor.refresh();
        assertThat(gauge("orphan", "feed_photo")).isZero();
        file("photos/" + UUID.randomUUID() + ".jpg", Duration.ofDays(3));
        monitor.refresh();
        jdbc.execute("DROP TABLE group_events");
        monitor.refresh();
        assertThat(gauge("orphan", "feed_photo")).isEqualTo(1);
    }
}
