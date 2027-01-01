package com.shadowfit.global.config;

import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.jvm.ExecutorServiceMetrics;
import org.springframework.grpc.server.ServerBuilderCustomizer;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * [#598] Spring gRPC 서버(AI → Spring 콜백)의 핸들러 스레드 수에 상한을 건다.
 *
 * <p><b>왜</b> — 라이브러리 기본 실행기는 상한이 없다. 실측(2026-08-28·08-31, {@code loadtest/results/r598-remaining-handlers-2026-08-31/})에서
 * 핸들러 넷 모두 in-flight 가 들어온 동시성(c=5→80)을 그대로 따라갔고 plateau 가 없었다. 그런데 넷 다 동기 블로킹이고 DB 커넥션을
 * 잡는다 — 스레드를 늘려도 HikariCP(최대 15) 앞에서 기다릴 뿐이고, c=80 근처에서는 {@code Unavailable}·{@code Internal} 이 몰렸다.
 *
 * <p><b>왜 기본 7인가</b> — 새로 고른 숫자가 아니라 커넥션 풀에서 끌어낸 값이다.
 * <ul>
 *   <li>풀(15)은 HTTP 요청·스케줄러와 <b>같이</b> 쓴다. gRPC 콜백만으로 풀을 다 잡으면 앱 API 가 같이 멈춘다.</li>
 *   <li>콜백 하나가 커넥션을 최대 둘 잡을 수 있다 — 기준 추출({@code extractReferenceData})의 실패 기록이
 *       {@code ReferenceExtractionStatusService} 의 {@code REQUIRES_NEW} 로 한 번 더 빌린다. (세션 완료의 outbox 기록은
 *       같은 트랜잭션이라 하나다.)</li>
 *   <li>그래서 7 스레드 × 2 = 14 &lt; 15 — gRPC 콜백이 몰려도 풀이 바닥나지 않고 최소 1개가 남는다(중첩 대기로 서로 막히는 일도 없다).</li>
 * </ul>
 * 남는 호출은 실행기 큐에서 기다린다(커넥션 대기 대신 큐 대기 — 지연은 같고 Hikari 타임아웃 오류가 안 난다). 큐는 막지 않는다:
 * 거절하면 AI 쪽 재시도(#188) 계약을 새로 봐야 한다. AI 가 거는 데드라인(5초)이 지나면 그 호출은 AI 쪽에서 실패·재시도로 처리된다.
 *
 * <p>풀 크기를 바꾸면 이 값도 같이 본다({@code spring.datasource.hikari.maximum-pool-size}). 큐 길이는 Micrometer
 * {@code executor.queued{name=grpc-callback}} 로 보인다 — 운영에서 0 이 아니게 자주 뜨면 그때 근거를 갖고 올린다.
 */
@Configuration
public class GrpcServerExecutorConfig {

    static final String EXECUTOR_NAME = "grpc-callback";

    /**
     * 실행기를 빈으로 내놓지 않는다 — {@code Executor} 빈이 하나라도 생기면 Spring Boot 의 기본 작업 실행기
     * (`@Async`·afterCommit 세션 시작이 쓰는 것)가 물러나 그 일들이 이 풀이나 다른 실행기로 옮겨갈 수 있다.
     * 그래서 풀은 이 configurer 안에 숨기고, 컨텍스트가 닫힐 때 같이 닫는다.
     */
    @Bean
    public CallbackExecutorConfigurer grpcCallbackExecutorConfigurer(
            @Value("${shadowfit.grpc.server.threads:7}") int threads, MeterRegistry registry) {
        return new CallbackExecutorConfigurer(threads, registry);
    }

    public static final class CallbackExecutorConfigurer implements ServerBuilderCustomizer<NettyServerBuilder>, DisposableBean {
        private final ExecutorService pool;

        CallbackExecutorConfigurer(int threads, MeterRegistry registry) {
            if (threads < 1) {
                throw new IllegalArgumentException("shadowfit.grpc.server.threads 는 1 이상이어야 한다: " + threads);
            }
            this.pool = ExecutorServiceMetrics.monitor(registry,
                    Executors.newFixedThreadPool(threads, namedThreads(EXECUTOR_NAME)), EXECUTOR_NAME, List.of());
        }

        @Override
        public void customize(NettyServerBuilder builder) {
            builder.executor(pool);
        }

        @Override
        public void destroy() {
            pool.shutdown();
        }
    }

    static ThreadFactory namedThreads(String prefix) {
        AtomicInteger seq = new AtomicInteger();
        return r -> {
            Thread t = new Thread(r, prefix + "-" + seq.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }
}
