package com.shadowfit.service.exercise;

import com.shadowfit.global.observability.SessionMetrics;
import com.shadowfit.grpc.AnalyzeRequest;
import com.shadowfit.grpc.AnalyzeResponse;
import com.shadowfit.grpc.ExerciseServiceGrpc;
import com.shadowfit.grpc.StopRequest;
import com.shadowfit.repository.exercise.ExerciseReferenceReader;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptor;
import io.grpc.ClientInterceptors;
import io.grpc.ForwardingClientCall.SimpleForwardingClientCall;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 채널이 «호출을 시작하다가» 예외를 던질 때(#1548, 대기 진입과 겹친 호출) — 사라지지 않고 다시 걸리거나 실패로 온다. */
class AiCallStartFailureTest {

    private final AtomicInteger starts = new AtomicInteger();
    private final AtomicInteger received = new AtomicInteger();
    private volatile int failures; // 앞에서부터 이만큼의 시작이 예외를 던진다
    private volatile Iterable<String> authHeaders;
    private Server server;
    private ManagedChannel channel;
    private AiChannelPool pool;

    @BeforeEach
    void setUp() throws Exception {
        server = NettyServerBuilder.forAddress(new InetSocketAddress("127.0.0.1", 0))
                .addService(new ExerciseServiceGrpc.ExerciseServiceImplBase() {
                    @Override
                    public void startAnalysis(AnalyzeRequest request, StreamObserver<AnalyzeResponse> out) {
                        received.incrementAndGet();
                        out.onNext(AnalyzeResponse.newBuilder().setSuccess(true).setSessionId(request.getSessionId()).build());
                        out.onCompleted();
                    }
                })
                .intercept(new ServerInterceptor() {
                    @Override
                    public <Q, R> ServerCall.Listener<Q> interceptCall(ServerCall<Q, R> call, Metadata h, ServerCallHandler<Q, R> next) {
                        authHeaders = h.getAll(Metadata.Key.of("Authorization", Metadata.ASCII_STRING_MARSHALLER));
                        return next.startCall(call, h);
                    }
                })
                .build().start();
        channel = NettyChannelBuilder.forAddress("127.0.0.1", server.getPort()).usePlaintext().build();
        // 진짜 채널의 예외와 같은 모양: 시작 전에 던지고, 그 호출은 그 뒤로 쓸 수 없다.
        Channel flaky = ClientInterceptors.intercept(channel, new ClientInterceptor() {
            @Override
            public <Q, R> ClientCall<Q, R> interceptCall(MethodDescriptor<Q, R> method, CallOptions options, Channel next) {
                return new SimpleForwardingClientCall<>(next.newCall(method, options)) {
                    @Override
                    public void start(Listener<R> listener, Metadata headers) {
                        if (starts.incrementAndGet() <= failures) {
                            throw new IllegalStateException("Resolution is pending");
                        }
                        super.start(listener, headers);
                    }
                };
            }
        });
        pool = AiChannelPool.ofStubs("static://ai:8585", 1, "t",
                List.of(ExerciseServiceGrpc.newStub(flaky)), List.of(ExerciseServiceGrpc.newBlockingStub(flaky)));
    }

    @AfterEach
    void tearDown() {
        channel.shutdownNow();
        server.shutdownNow();
    }

    @Test
    @DisplayName("한 번 실패하면 다시 걸어 AI 에 정확히 한 번 닿는다 — 인증 헤더도 한 번만 붙는다")
    void retriesOnce() {
        failures = 1;
        AnalyzeResponse response = pool.blockingStub(0).startAnalysis(AnalyzeRequest.newBuilder().setSessionId(7).build());
        assertThat(response.getSessionId()).isEqualTo(7);
        assertThat(received).hasValue(1);
        assertThat(authHeaders).containsExactly("Bearer t");
    }

    @Test
    @DisplayName("두 번 다 실패하면 블로킹 호출은 StatusRuntimeException(UNAVAILABLE) — 중단·재부착이 이미 처리하는 모양")
    void blockingCallGetsStatus() {
        failures = Integer.MAX_VALUE;
        assertThatThrownBy(() -> pool.blockingStub(0).stopAnalysis(StopRequest.getDefaultInstance()))
                .isInstanceOfSatisfying(StatusRuntimeException.class,
                        e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.UNAVAILABLE));
        assertThat(starts).hasValue(2);
    }

    @Test
    @DisplayName("운동 시작이 끝내 실패하면 세션을 FAILED 로 바꾸고 지표를 남기고 서킷 허가를 돌려준다")
    void startFailureReachesSessionAndCircuit() {
        failures = Integer.MAX_VALUE;
        CircuitBreaker cb = CircuitBreaker.of("t", CircuitBreakerConfig.custom()
                .slidingWindowSize(10).minimumNumberOfCalls(10).permittedNumberOfCallsInHalfOpenState(1).build());
        cb.transitionToOpenState();
        cb.transitionToHalfOpenState();
        ExerciseReferenceReader reader = mock(ExerciseReferenceReader.class);
        when(reader.read(any())).thenReturn(List.of());
        AiWorkers workers = mock(AiWorkers.class);
        when(workers.circuitBreaker(anyLong())).thenReturn(cb);
        when(workers.asyncStub(anyLong())).thenAnswer(i -> pool.asyncStub(0));
        SessionService sessions = mock(SessionService.class);
        SessionMetrics metrics = mock(SessionMetrics.class);

        new AnalysisRequestSender(reader, sessions, metrics, workers, Clock.systemUTC()).send(
                new AnalysisStartCommand(1L, 1L, "x", "BEGINNER", "n", "FULL", new SessionTargets("squat", 5, 2, 80, 60), null));

        verify(sessions, timeout(3000)).markAsFailedIfStillInProgress(eq(1L), any(), eq(true));
        verify(metrics).aiCallLatency(eq("start"), eq("grpc-error"), anyLong());
        // 실패로 세어져 다시 열렸다 — 허가가 새면 HALF_OPEN 에 그대로 갇힌다
        assertThat(cb.getState()).isEqualTo(CircuitBreaker.State.OPEN);
    }
}
