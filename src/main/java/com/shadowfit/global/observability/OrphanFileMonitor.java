package com.shadowfit.global.observability;

import com.shadowfit.service.photo.FeedPhotoBucket;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 파일(디스크, 피드 사진은 S3 도)과 DB 의 참조를 매일 비교해 어긋난 수를 센다 (자동화 후보 §2-2).
 *
 * <ul>
 *   <li>{@code shadowfit.files.orphan{store}} — 파일은 있는데 가리키는 행이 없다. 사진 삭제가 대부분 {@code deleteQuietly} 라
 *       실패하면 로그만 남고 파일이 남는다. 탈퇴 회원 사진이면 «지체 없이 파기» 와 어긋난다.</li>
 *   <li>{@code shadowfit.files.missing{store}} — 행은 있는데 파일이 없다. 화면에서 깨진 사진·재추출 불가로 보인다.</li>
 * </ul>
 *
 * <p><b>세기만 하고 지우지 않는다</b>(문서가 정한 순서 — 먼저 세고, 쌓이면 지우는 쪽으로). 비교를 잘못 짜면 멀쩡한 사진을 지운다.
 *
 * <p>파일을 쓴 뒤 행을 커밋하기까지, 행을 지운 뒤 아웃박스가 파일을 지우기까지 틈이 있어 {@link #GRACE} 보다 새 파일은 세지 않는다.
 * ⚠️ Claude 선택(사용자 미확정, 2026-12-24): 24시간 — 아웃박스 재시도는 늦어도 약 30분이면 끝나므로 넉넉하다.
 */
@Slf4j
@Service
public class OrphanFileMonitor {

    static final Duration GRACE = Duration.ofHours(24);

    enum Store {
        FEED_PHOTO("feed_photo", "SELECT payload FROM group_events WHERE payload LIKE '%/feed-photos/%'",
                Pattern.compile("/feed-photos/([0-9a-f\\-]{36}\\.(?:jpg|png|webp))"),
                Pattern.compile("[0-9a-f\\-]{36}\\.(?:jpg|png|webp)")),
        REFERENCE_VIDEO("reference_video", "SELECT reference_video_path FROM exercises WHERE reference_video_path IS NOT NULL",
                Pattern.compile("^(.+)$"),
                Pattern.compile("\\d+/[0-9a-f\\-]{36}\\.mp4"));

        final String tag;
        final String sql;
        /** DB 값에서 파일 이름(루트 기준 상대 경로)을 꺼낸다. */
        final Pattern reference;
        /** 우리가 만든 이름만 센다 — .gitkeep 같은 다른 파일은 건드릴 것도 아니다. */
        final Pattern file;

        Store(String tag, String sql, Pattern reference, Pattern file) {
            this.tag = tag;
            this.sql = sql;
            this.reference = reference;
            this.file = file;
        }
    }

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final FeedPhotoBucket photoBucket; // null 이면 사진은 디스크에만 있다
    private final Map<Store, Path> roots;
    private final JobRunRecorder jobRuns;
    private final Map<Store, AtomicLong> orphans = new HashMap<>();
    private final Map<Store, AtomicLong> missing = new HashMap<>();

    @Autowired
    public OrphanFileMonitor(JdbcTemplate jdbc, MeterRegistry registry, Clock clock,
                             @Value("${feed-photo.dir:./data/feed-photos}") String feedPhotoDir,
                             @Value("${reference-video.dir:./data/reference-videos}") String referenceVideoDir,
                             ObjectProvider<FeedPhotoBucket> photoBucket, JobRunRecorder jobRuns) {
        this(jdbc, registry, clock, feedPhotoDir, referenceVideoDir, photoBucket.getIfAvailable(), jobRuns);
    }

    OrphanFileMonitor(JdbcTemplate jdbc, MeterRegistry registry, Clock clock, String feedPhotoDir, String referenceVideoDir,
                      FeedPhotoBucket photoBucket, JobRunRecorder jobRuns) {
        this.jdbc = jdbc;
        this.jobRuns = jobRuns;
        this.clock = clock;
        this.photoBucket = photoBucket;
        this.roots = Map.of(Store.FEED_PHOTO, Paths.get(feedPhotoDir), Store.REFERENCE_VIDEO, Paths.get(referenceVideoDir));
        for (Store s : Store.values()) {
            orphans.put(s, new AtomicLong());
            missing.put(s, new AtomicLong());
            Gauge.builder("shadowfit.files.orphan", orphans.get(s), AtomicLong::get).tag("store", s.tag)
                    .description("가리키는 행이 없는 파일 수(하루 1회 갱신, 정상 0)").register(registry);
            Gauge.builder("shadowfit.files.missing", missing.get(s), AtomicLong::get).tag("store", s.tag)
                    .description("행은 있는데 파일이 없는 수(하루 1회 갱신, 정상 0)").register(registry);
        }
    }

    /** 매일 04:50 — 다른 야간 점검(04:30·04:40) 뒤. 한쪽이 실패해도 다른 쪽은 센다. */
    @SchedulerLock(name = "orphanFileMonitor", lockAtMostFor = "PT10M", lockAtLeastFor = "PT1M")
    @Scheduled(cron = DailyJob.Cron.ORPHAN_FILE, zone = "Asia/Seoul")
    public void refresh() {
        try (CorrelationIds.Scope tick = CorrelationIds.startTask("orphan-file-check")) {
            jobRuns.record(DailyJob.ORPHAN_FILE, this::checkAll);
        }
    }

    private long checkAll() {
        long found = 0;
        int failed = 0;
        for (Store s : Store.values()) {
            try {
                found += check(s);
            } catch (Exception e) {
                // 값은 직전 것을 그대로 둔다 — 0 으로 덮으면 «풀렸다» 로 보인다.
                log.error("파일 점검 실패 — {}", s.tag, e);
                failed++;
            }
        }
        if (failed > 0) {
            throw new IllegalStateException("파일 점검 " + failed + "개 실패");
        }
        return found;
    }

    private long check(Store s) {
        // 파일 목록을 먼저 읽는다. DB 를 먼저 읽으면 그 사이 올라온 글의 사진이 «행 없는 파일» 로 보일 수 있다(GRACE 가 한 번 더 막는다).
        Map<String, Instant> files = filesOf(s);
        Set<String> referenced = new HashSet<>();
        jdbc.query(s.sql, rs -> {
            Matcher m = s.reference.matcher(rs.getString(1));
            while (m.find()) {
                referenced.add(m.group(1));
            }
        });
        Instant before = clock.instant().minus(GRACE);
        long orphan = files.entrySet().stream()
                .filter(f -> !referenced.contains(f.getKey()) && f.getValue().isBefore(before)).count();
        // 목록을 읽은 뒤 생긴 파일도 있으니 «없음» 은 지금 다시 본다.
        long gone = referenced.stream().filter(r -> !files.containsKey(r) && !exists(s, r)).count();
        orphans.get(s).set(orphan);
        missing.get(s).set(gone);
        if (orphan > 0 || gone > 0) {
            log.warn("파일과 DB 가 어긋난다 — {} 행 없는 파일 {}개, 파일 없는 행 {}개 (§2-2)", s.tag, orphan, gone);
        }
        return orphan + gone;
    }

    private boolean exists(Store s, String name) {
        return Files.isRegularFile(roots.get(s).resolve(name))
                || (s == Store.FEED_PHOTO && photoBucket != null && photoBucket.exists(name));
    }

    private Map<String, Instant> filesOf(Store s) {
        Path root = roots.get(s);
        Map<String, Instant> found = new HashMap<>();
        if (s == Store.FEED_PHOTO && photoBucket != null) {
            photoBucket.list().forEach((name, at) -> {
                if (s.file.matcher(name).matches()) {
                    found.put(name, at);
                }
            });
        }
        if (!Files.isDirectory(root)) {
            return found; // 한 번도 올린 적이 없으면 폴더가 없다
        }
        try (Stream<Path> walk = Files.walk(root, 2)) {
            for (Path p : (Iterable<Path>) walk.filter(Files::isRegularFile)::iterator) {
                String name = root.relativize(p).toString().replace('\\', '/');
                if (s.file.matcher(name).matches()) {
                    found.put(name, Files.getLastModifiedTime(p).toInstant());
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return found;
    }
}
