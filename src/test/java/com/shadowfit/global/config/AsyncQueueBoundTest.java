package com.shadowfit.global.config;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * @Async 풀 상한과 넘칠 때의 동작 (문서 38 D6, 2026-12-02 결정: CallerRuns).
 */
@DisplayName("applicationTaskExecutor 큐 상한 — 넘치면 제출한 스레드가 직접 실행(D6)")
class AsyncQueueBoundTest {

    @Test
    @DisplayName("풀·큐가 다 차면 거절하지 않고 제출한 스레드에서 돈다, 그 횟수를 센다")
    void callerRunsWhenSaturated() throws Exception {
        MeterRegistry registry = new SimpleMeterRegistry();
        Counter counter = registry.counter(AsyncConfig.CALLER_RUNS_METRIC);
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(1);
        executor.setRejectedExecutionHandler(AsyncConfig.countingCallerRuns(counter));
        executor.initialize();
        try {
            CountDownLatch release = new CountDownLatch(1);
            Runnable blocker = () -> {
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            };
            executor.execute(blocker); // 워커 1개를 붙잡는다
            executor.execute(blocker); // 큐 1칸을 채운다

            AtomicReference<String> ranOn = new AtomicReference<>();
            executor.execute(() -> ranOn.set(Thread.currentThread().getName())); // 넘친다

            assertThat(ranOn.get()).as("넘친 작업은 제출한 스레드에서 즉시 돈다(유실 없음)")
                    .isEqualTo(Thread.currentThread().getName());
            assertThat(counter.count()).isEqualTo(1.0);
            release.countDown();
        } finally {
            executor.shutdown();
        }
    }

    @Test
    @DisplayName("종료 중인 풀에서는 세지 않는다(CallerRuns 도 버린다)")
    void doesNotCountAfterShutdown() {
        Counter counter = new SimpleMeterRegistry().counter(AsyncConfig.CALLER_RUNS_METRIC);
        ThreadPoolExecutor pool = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
                new java.util.concurrent.LinkedBlockingQueue<>(1));
        pool.shutdown();
        AtomicReference<Boolean> ran = new AtomicReference<>(false);

        AsyncConfig.countingCallerRuns(counter).rejectedExecution(() -> ran.set(true), pool);

        assertThat(counter.count()).isZero();
        assertThat(ran.get()).isFalse();
    }

    @SpringBootTest(properties = {
            "spring.task.execution.pool.core-size=2",
            "spring.task.execution.pool.max-size=3",
            "spring.task.execution.pool.queue-capacity=7"})
    @DisplayName("설정 → 빈 — spring.task.execution.pool.* 가 applicationTaskExecutor 에 그대로 걸리고, 넘침 정책이 Abort 가 아니다")
    static class Wired {
        @Autowired
        @Qualifier("applicationTaskExecutor")
        private TaskExecutor taskExecutor;

        @Test
        @DisplayName("core·max·큐 상한이 설정대로, 넘치면 CallerRuns 류")
        void configuredFromProperties() {
            ThreadPoolTaskExecutor executor = (ThreadPoolTaskExecutor) taskExecutor;
            assertThat(executor.getCorePoolSize()).isEqualTo(2);
            assertThat(executor.getMaxPoolSize()).isEqualTo(3);
            assertThat(executor.getQueueCapacity()).isEqualTo(7);
            assertThat(executor.getThreadPoolExecutor().getRejectedExecutionHandler())
                    .isNotInstanceOf(ThreadPoolExecutor.AbortPolicy.class);
        }
    }

    /** 테스트 클래스패스의 application.yml 이 운영 파일을 통째로 대신하므로, 운영 파일은 직접 읽어 본다. */
    @Test
    @DisplayName("운영 application.yml 에 큐 상한(기본 100)·풀 크기가 적혀 있다 — 빠지면 Boot 기본값(무한 큐)으로 돌아간다")
    void productionYamlHasBounds() throws Exception {
        String yaml = java.nio.file.Files.readString(java.nio.file.Path.of("src/main/resources/application.yml"));
        Object root = new org.yaml.snakeyaml.Yaml().load(yaml);
        @SuppressWarnings("unchecked")
        java.util.Map<String, Object> pool = (java.util.Map<String, Object>)
                ((java.util.Map<String, Object>) ((java.util.Map<String, Object>) ((java.util.Map<String, Object>)
                        ((java.util.Map<String, Object>) root).get("spring")).get("task")).get("execution")).get("pool");
        assertThat(String.valueOf(pool.get("queue-capacity"))).isEqualTo("${ASYNC_QUEUE_CAPACITY:100}");
        assertThat(String.valueOf(pool.get("core-size"))).isEqualTo("${ASYNC_POOL_CORE:8}");
        assertThat(String.valueOf(pool.get("max-size"))).isEqualTo("${ASYNC_POOL_MAX:16}");
    }
}
