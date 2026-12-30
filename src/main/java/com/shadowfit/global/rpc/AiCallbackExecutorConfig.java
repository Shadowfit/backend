package com.shadowfit.global.rpc;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.jvm.ExecutorServiceMetrics;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * AI 콜백(저장)을 처리하는 고정 크기 풀. 톰캣 스레드 수가 아니라 이 값이 동시 저장 수를 정한다 — gRPC 때의 콜백 풀
 * 크기(7)를 그대로 옮겼다.
 */
@Configuration
public class AiCallbackExecutorConfig {

    public static final String EXECUTOR_NAME = "ai-callback";

    @Bean(destroyMethod = "shutdown")
    public ExecutorService aiCallbackExecutor(@Value("${shadowfit.rpc.server.threads:7}") int threads,
                                              MeterRegistry registry) {
        if (threads < 1) {
            throw new IllegalArgumentException("shadowfit.rpc.server.threads 는 1 이상이어야 한다: " + threads);
        }
        AtomicInteger seq = new AtomicInteger();
        ThreadFactory factory = r -> {
            Thread t = new Thread(r, EXECUTOR_NAME + "-" + seq.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
        return ExecutorServiceMetrics.monitor(registry, Executors.newFixedThreadPool(threads, factory),
                EXECUTOR_NAME, List.of());
    }
}
