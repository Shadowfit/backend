package com.shadowfit.global.config;

import io.grpc.ManagedChannel;
import io.grpc.MethodDescriptor;
import io.grpc.Server;
import io.grpc.ServerServiceDefinition;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.ClientCalls;
import io.grpc.stub.ServerCalls;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** [#598] gRPC 서버 핸들러가 상한 있는 실행기에서 돈다 — 동시 호출이 몰려도 동시에 도는 핸들러 수가 상한을 안 넘는다. */
class GrpcServerExecutorConfigTest {

    private static final MethodDescriptor.Marshaller<String> STR = new MethodDescriptor.Marshaller<>() {
        @Override public InputStream stream(String v) { return new ByteArrayInputStream(v.getBytes(StandardCharsets.UTF_8)); }
        @Override public String parse(InputStream in) {
            try { return new String(in.readAllBytes(), StandardCharsets.UTF_8); } catch (Exception e) { throw new RuntimeException(e); }
        }
    };
    private static final MethodDescriptor<String, String> SLOW = MethodDescriptor.<String, String>newBuilder()
            .setType(MethodDescriptor.MethodType.UNARY).setFullMethodName("t.T/slow")
            .setRequestMarshaller(STR).setResponseMarshaller(STR).build();

    @Test
    void handlersRunOnBoundedNamedPool() throws Exception {
        int threads = 3, calls = 12;
        var configurer = new GrpcServerExecutorConfig.CallbackExecutorConfigurer(threads, new SimpleMeterRegistry());
        AtomicInteger running = new AtomicInteger(), peak = new AtomicInteger();
        Set<String> names = ConcurrentHashMap.newKeySet();
        CountDownLatch release = new CountDownLatch(1);

        ServerServiceDefinition svc = ServerServiceDefinition.builder("t.T")
                .addMethod(SLOW, ServerCalls.asyncUnaryCall((req, obs) -> {
                    names.add(Thread.currentThread().getName());
                    peak.accumulateAndGet(running.incrementAndGet(), Math::max);
                    try { release.await(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
                    running.decrementAndGet();
                    obs.onNext(req);
                    obs.onCompleted();
                })).build();

        // 운영과 같은 전송(netty-shaded)으로 띄운다 — in-process 전송은 이 클래스패스에서 grpc-core 와 판이 안 맞는다.
        NettyServerBuilder sb = NettyServerBuilder.forPort(0).addService(svc);
        configurer.customize(sb);
        Server server = sb.build().start();
        ManagedChannel ch = NettyChannelBuilder.forAddress("localhost", server.getPort()).usePlaintext().build();
        ExecutorService clients = Executors.newFixedThreadPool(calls);
        try {
            List<Future<String>> fs = new ArrayList<>();
            for (int i = 0; i < calls; i++) {
                String body = "r" + i;
                fs.add(clients.submit(() -> ClientCalls.blockingUnaryCall(ch, SLOW, io.grpc.CallOptions.DEFAULT, body)));
            }
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (peak.get() < threads && System.nanoTime() < until) Thread.sleep(20);   // 첫 연결이 느릴 수 있다
            Thread.sleep(300);                 // 나머지 호출이 도착해도 더 늘지 않는지 본다
            assertThat(peak.get()).isEqualTo(threads);   // 상한까지만 동시에 돈다 — 나머지는 큐에서 기다린다
            release.countDown();
            for (Future<String> f : fs) assertThat(f.get(5, TimeUnit.SECONDS)).startsWith("r");   // 큐에 있던 것도 모두 처리
            assertThat(names).allMatch(n -> n.startsWith("grpc-callback-")).hasSizeLessThanOrEqualTo(threads);
        } finally {
            clients.shutdownNow();
            ch.shutdownNow();
            server.shutdownNow();
            configurer.destroy();
        }
    }

    @Test
    void rejectsNonPositiveThreads() {
        assertThatThrownBy(() -> new GrpcServerExecutorConfig.CallbackExecutorConfigurer(0, new SimpleMeterRegistry()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
