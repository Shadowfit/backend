package com.shadowfit.service.exercise;

import com.shadowfit.global.observability.SessionMetrics;
import com.shadowfit.model.outbox.DispatchOutcome;
import com.shadowfit.model.outbox.OutboxEvent;
import com.shadowfit.support.MySqlContainerSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 종료 알림 한 건이 어디서 시간을 쓰는지 재는 측정판(#573). 합격선이 없으므로 평소에는 돌지 않는다.
 *
 * <p>기록끼리 원인이 갈렸다 — 로컬(ai-stop-drain-2026-08-23)은 «건마다 하는 커밋», EC2(outbox-throughput-fine-2026-08-26)는
 * «AI 쪽». 후자는 건당 시간을 재지 않았다. 여기서는 선점·송신·결과 기록을 따로 재고, 의심하는 것을 하나씩만 바꾼다.
 * <ul>
 *   <li>커밋이 원인이면 디스크 동기화를 끈 판({@code PER_ROW_COMMIT}, 동기화 끔)에서 기록 시간이 사라진다.</li>
 *   <li>AI 가 원인이면 AI 응답을 늦춘 판에서만 느려지고, 커밋을 묶어도 빨라지지 않는다.</li>
 * </ul>
 * 디스크 동기화를 끄는 것은 원인을 가르는 대조군이지 해결 후보가 아니다.
 *
 * <p>AI 는 정해진 시간만큼 자는 가짜다 — 실제 AI 서버의 처리량은 여기서 안 보인다. tick 사이 1초 대기도 뺐다.
 *
 * <pre>OUTBOX_DRAIN_PROBE=true ./gradlew :backend:test --tests '*OutboxDrainCostRaceTest'</pre>
 */
@EnabledIfEnvironmentVariable(named = "OUTBOX_DRAIN_PROBE", matches = "true")
@SpringBootTest(properties = {"scheduling.enabled=false", "grpc.server.port=-1"})
@ActiveProfiles("race")
@DisplayName("아웃박스 종료 알림 — 건당 시간 나누기 (실 MySQL)")
class OutboxDrainCostRaceTest extends MySqlContainerSupport {

    // 아래 네 값은 Claude 선택(사용자 미확정). 3ms = 로컬에서 잰 AI 처리 시간(2.75ms), 50ms = «AI 가 바쁠 때» 를 가정한 값(실측 아님).
    private static final int ROWS = 60;
    private static final int[] AI_MILLIS = {3, 50};
    private static final int PARALLEL = 4;
    private static final int ROUNDS = 2;

    private enum Arm { PER_ROW_COMMIT, BATCH_COMMIT, PARALLEL_PUBLISHERS }

    private record Result(Arm arm, int aiMs, boolean sync, double perSec, double claimMs, double sendMs, double recordMs) { }

    @Autowired @Qualifier("outboxEventStore") private OutboxEventStore store;
    @Autowired private SessionMetrics sessionMetrics;
    @Autowired private JdbcTemplate jdbcTemplate;

    @AfterEach
    void tearDown() throws Exception {
        setSync(true);
        jdbcTemplate.update("DELETE FROM outbox_events");
    }

    @Test
    void splitCostPerEvent() throws Exception {
        List<Runnable> plan = new ArrayList<>();
        List<Result> results = new ArrayList<>();
        for (int aiMs : AI_MILLIS) {
            for (boolean sync : new boolean[] {true, false}) {
                for (Arm arm : Arm.values()) {
                    plan.add(() -> results.add(run(arm, aiMs, sync)));
                }
            }
        }
        run(Arm.PER_ROW_COMMIT, 0, true); // 데우기 — 버린다
        for (int round = 0; round < ROUNDS; round++) {
            plan.forEach(Runnable::run);
            Collections.reverse(plan); // 판 순서가 결과에 섞이지 않게 뒤집어 한 번 더
        }

        System.out.printf("%n[drain] 단일 커밋: 동기화 켬 %.2fms · 끔 %.2fms%n", commitMillis(true), commitMillis(false));
        System.out.println("[drain] | 방식 | AI 응답 | 디스크 동기화 | 초당 건수 | 선점/건 | 송신/건 | 기록/건 |");
        results.stream().sorted(java.util.Comparator.comparingInt(Result::aiMs).thenComparing(Result::sync, Collections.reverseOrder())
                        .thenComparing(Result::arm))
                .forEach(r -> System.out.printf("[drain] | %s | %dms | %s | %.1f | %.2fms | %.2fms | %.2fms |%n", r.arm(), r.aiMs(),
                        r.sync() ? "켬" : "끔", r.perSec(), r.claimMs(), r.sendMs(), r.recordMs()));
        assertThat(results).hasSize(plan.size() * ROUNDS);
    }

    private Result run(Arm arm, int aiMs, boolean sync) {
        try {
            setSync(sync);
            seed();
            Timers t = new Timers();
            long started = System.nanoTime();
            switch (arm) {
                case PER_ROW_COMMIT -> drain(t, aiMs, false);
                case BATCH_COMMIT -> drain(t, aiMs, true);
                case PARALLEL_PUBLISHERS -> {
                    ExecutorService pool = Executors.newFixedThreadPool(PARALLEL);
                    try {
                        List<Future<?>> futures = new ArrayList<>();
                        for (int i = 0; i < PARALLEL; i++) {
                            futures.add(pool.submit(() -> drain(t, aiMs, false)));
                        }
                        for (Future<?> f : futures) {
                            f.get();
                        }
                    } finally {
                        pool.shutdownNow();
                    }
                }
            }
            double seconds = (System.nanoTime() - started) / 1e9;
            assertThat(count("SENT")).as("%s 가 전부 보냈다", arm).isEqualTo(ROWS);
            assertThat(t.sent.get()).as("%s 가 한 번씩만 보냈다", arm).isEqualTo(ROWS);
            return new Result(arm, aiMs, sync, ROWS / seconds, t.perEvent(t.claim), t.perEvent(t.send), t.perEvent(t.record));
        } catch (Exception e) {
            throw new IllegalStateException(arm + " 측정 실패", e);
        }
    }

    /** 실제 발행기 코드({@link AbstractOutboxPublisher#tick})를 그대로 돌린다. 송신만 가짜이고, 묶음 여부만 바꾼다. */
    private void drain(Timers t, int aiMs, boolean batchCommit) {
        AbstractOutboxPublisher publisher = new AbstractOutboxPublisher(new TimedStore(store, t), sessionMetrics, "probe", 10, 300) {
            @Override
            protected DispatchOutcome dispatch(OutboxEvent event, boolean possiblyRedelivered) {
                fakeAi(t, aiMs);
                return DispatchOutcome.SENT;
            }

            @Override
            protected boolean canDeferSentRecord(OutboxEvent event) {
                return batchCommit;
            }
        };
        while (count("PENDING") > 0) {
            publisher.tick();
        }
    }

    private static void fakeAi(Timers t, int millis) {
        long s = System.nanoTime();
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        t.send.addAndGet(System.nanoTime() - s);
        t.sent.incrementAndGet();
    }

    private void seed() {
        jdbcTemplate.update("DELETE FROM outbox_events");
        List<Object[]> rows = new ArrayList<>();
        for (int i = 0; i < ROWS; i++) {
            rows.add(new Object[] {i, i});
        }
        jdbcTemplate.batchUpdate("INSERT INTO outbox_events (aggregate_type, aggregate_id, event_type, payload, status) "
                + "VALUES ('SESSION', ?, 'STOP_ANALYSIS', JSON_OBJECT('sessionId', ?), 'PENDING')", rows);
    }

    private int count(String status) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE status = ?", Integer.class, status);
    }

    private double commitMillis(boolean sync) throws Exception {
        setSync(sync);
        seed();
        long s = System.nanoTime();
        for (int i = 0; i < ROWS; i++) {
            jdbcTemplate.update("UPDATE outbox_events SET retry_count = retry_count + 1 ORDER BY id LIMIT 1");
        }
        return (System.nanoTime() - s) / 1e6 / ROWS;
    }

    private static void setSync(boolean on) throws Exception {
        try (Connection root = DriverManager.getConnection(MYSQL.getJdbcUrl(), "root", MYSQL.getPassword());
             Statement st = root.createStatement()) {
            st.execute("SET GLOBAL innodb_flush_log_at_trx_commit = " + (on ? 1 : 0));
            st.execute("SET GLOBAL sync_binlog = " + (on ? 1 : 0));
        }
    }

    /** 스레드별 시간을 더한 값 ÷ 건수. 동시에 여럿이 돌면 합이 벽시계보다 크다 — 건당 비용으로만 읽는다. */
    private static final class Timers {
        final AtomicLong claim = new AtomicLong();
        final AtomicLong send = new AtomicLong();
        final AtomicLong record = new AtomicLong();
        final AtomicLong sent = new AtomicLong();

        double perEvent(AtomicLong nanos) {
            return nanos.get() / 1e6 / ROWS;
        }
    }

    /** 실제 저장소 빈에 넘기면서 시간만 잰다. */
    private static final class TimedStore extends OutboxEventStore {
        private final OutboxEventStore target;
        private final Timers timers;

        TimedStore(OutboxEventStore target, Timers timers) {
            super(null, java.util.Set.of(), 0, 0, null);
            this.target = target;
            this.timers = timers;
        }

        private <T> T time(AtomicLong total, java.util.function.Supplier<T> call) {
            long s = System.nanoTime();
            try {
                return call.get();
            } finally {
                total.addAndGet(System.nanoTime() - s);
            }
        }

        @Override public LocalDateTime now() {
            return target.now();
        }

        @Override public long lockTimeoutSeconds() {
            return target.lockTimeoutSeconds();
        }

        @Override public List<OutboxEvent> claimPending(String by) {
            return time(timers.claim, () -> target.claimPending(by));
        }

        @Override public List<OutboxEvent> claimStale(String by) {
            return time(timers.claim, () -> target.claimStale(by));
        }

        @Override public int recordSent(Long id, String by, LocalDateTime at) {
            return time(timers.record, () -> target.recordSent(id, by, at));
        }

        @Override public java.util.Set<Long> recordSentBatch(List<Long> ids, String by, LocalDateTime at) {
            return time(timers.record, () -> target.recordSentBatch(ids, by, at));
        }
    }
}
