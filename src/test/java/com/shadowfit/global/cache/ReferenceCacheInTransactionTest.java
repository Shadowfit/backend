package com.shadowfit.global.cache;

import com.shadowfit.model.exercise.Category;
import com.shadowfit.model.exercise.Exercise;
import com.shadowfit.model.exercise.ExerciseReference;
import com.shadowfit.repository.exercise.CategoryRepository;
import com.shadowfit.repository.exercise.ExerciseReferenceRepository;
import com.shadowfit.repository.exercise.ExercisesRepository;
import com.shadowfit.repository.exercise.ExerciseReferenceReader;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.CacheManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 트랜잭션 안에서 기준 좌표를 읽을 때 {@code sync = true} 캐시가 만드는 두 문제 (#1564). 재부착·리포트가 이 경로다.
 *
 * <ul>
 *   <li><b>연결 풀 막힘</b> — {@code sync} 는 키를 잠근 채 불러온다. 트랜잭션 밖의 불러오기(세션 시작의 비동기 전송)는 «키 잠금 → 연결»
 *       순서인데 안의 요청은 «연결 → 키 잠금» 으로 기다린다. 안의 요청이 연결을 다 쥐면 연결 대기 시간(운영 30초) 동안 서로 막힌다.</li>
 *   <li><b>옛 값 되살리기</b> — 앞서 스냅숏을 고정한 트랜잭션(REPEATABLE READ)이 방금 비운 캐시를 옛 기준으로 채운다. 그 뒤의 새 세션이
 *       최대 1시간 옛 기준으로 채점된다.</li>
 * </ul>
 */
@SpringBootTest(properties = {
        "spring.datasource.hikari.maximum-pool-size=3",
        "spring.datasource.hikari.connection-timeout=3000",
        "scheduling.enabled=false"})
@DisplayName("트랜잭션 안에서 기준 좌표 캐시를 읽을 때")
class ReferenceCacheInTransactionTest {

    private static final int POOL = 3;

    @Autowired ExerciseReferenceReader reader;
    @Autowired ExerciseReferenceRepository referenceRepository;
    @Autowired ExercisesRepository exercisesRepository;
    @Autowired CategoryRepository categoryRepository;
    @Autowired CacheManager cacheManager;
    @Autowired TransactionTemplate tx;
    @Autowired HikariDataSource dataSource;
    @Autowired JdbcTemplate jdbc;

    private Long exerciseId;
    private Long categoryId;

    @AfterEach
    void cleanUp() {
        tx.executeWithoutResult(s -> {
            referenceRepository.deleteByExerciseId(exerciseId);
            exercisesRepository.deleteById(exerciseId);
            categoryRepository.deleteById(categoryId);
        });
        cacheManager.getCache("exerciseReferences").clear();
    }

    @Test
    @DisplayName("연결을 다 쥔 트랜잭션들이 같은 키를 읽어도, 밖에서 불러오던 요청까지 모두 끝난다")
    void transactionsDoNotWaitForALoaderThatNeedsTheirConnection() throws Exception {
        createReferences();
        cacheManager.getCache("exerciseReferences").clear();

        CountDownLatch holding = new CountDownLatch(POOL);
        CountDownLatch loaderWaiting = new CountDownLatch(1);
        ExecutorService threads = Executors.newFixedThreadPool(POOL + 1);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < POOL; i++) {
                results.add(threads.submit(() -> tx.execute(s -> {
                    exercisesRepository.count(); // 연결을 쥔다
                    holding.countDown();
                    await(loaderWaiting);
                    return reader.read(exerciseId).size();
                })));
            }
            await(holding);
            // 트랜잭션 밖 — 키를 잠그고 연결을 기다린다.
            results.add(threads.submit(() -> reader.read(exerciseId).size()));
            long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (dataSource.getHikariPoolMXBean().getThreadsAwaitingConnection() == 0) {
                assertThat(System.nanoTime()).as("밖의 불러오기가 연결을 기다려야 시험이 된다").isLessThan(limit);
                Thread.sleep(5);
            }
            long started = System.nanoTime();
            loaderWaiting.countDown();

            for (Future<Integer> r : results) assertThat(r.get(20, TimeUnit.SECONDS)).isEqualTo(4);
            assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started))
                    .as("연결 대기 시간(3초)이 지나서야 풀린 것이 아니다").isLessThan(1500);
        } finally {
            loaderWaiting.countDown();
            threads.shutdownNow();
        }
    }

    @Test
    @DisplayName("기준을 바꾸기 전에 시작한 트랜잭션이 읽어도, 그 뒤의 요청은 새 기준을 본다")
    void oldSnapshotDoesNotRefillTheCache() {
        createReferences();
        cacheManager.getCache("exerciseReferences").clear();
        TransactionTemplate snapshot = new TransactionTemplate(tx.getTransactionManager());
        snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ); // 운영 MySQL 의 기본값

        snapshot.executeWithoutResult(s -> {
            referenceRepository.count(); // 스냅숏을 고정한다
            CompletableFuture.runAsync(() -> { // 다른 연결에서 바꾸고 커밋한 뒤 비운다 — @CacheEvict 와 같은 순서
                jdbc.update("UPDATE exercise_references SET timestamp_sec = 99 WHERE exercise_id = ?", exerciseId);
                cacheManager.getCache("exerciseReferences").evict(exerciseId);
            }).orTimeout(10, TimeUnit.SECONDS).join();
            assertThat(reader.read(exerciseId)).as("이 트랜잭션은 옛 스냅숏을 본다 — 시험의 전제")
                    .noneMatch(r -> r.getTimestampSec() == 99);
        });

        assertThat(reader.read(exerciseId)).as("새 요청이 쓰는 기준").allMatch(r -> r.getTimestampSec() == 99);
    }

    @Test
    @DisplayName("캐시에 있으면 트랜잭션 안에서도 DB 를 치지 않고, 밖에서 읽으면 캐시를 채운다")
    void usesTheCacheWhenFilled() {
        createReferences();
        cacheManager.getCache("exerciseReferences").clear();

        tx.executeWithoutResult(s -> reader.read(exerciseId));
        assertThat(cacheManager.getCache("exerciseReferences").get(exerciseId)).as("안에서는 채우지 않는다").isNull();
        List<ExerciseReference> cached = reader.read(exerciseId);
        assertThat(cacheManager.getCache("exerciseReferences").get(exerciseId)).isNotNull();
        tx.executeWithoutResult(s -> assertThat(reader.read(exerciseId)).isSameAs(cached));
    }

    private void createReferences() {
        tx.executeWithoutResult(s -> {
            Category c = categoryRepository.save(Category.builder().name("POOL_T_" + System.nanoTime()).build());
            Exercise e = exercisesRepository.save(Exercise.builder()
                    .name("풀시험").code("POOL_T" + (System.nanoTime() % 100000)).category(c).build());
            referenceRepository.saveAll(IntStream.range(0, 4).mapToObj(i -> ExerciseReference.builder()
                    .exercise(e).timestampSec(i * 0.5).jointCoordinates("[]").build()).toList());
            categoryId = c.getId();
            exerciseId = e.getId();
        });
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
