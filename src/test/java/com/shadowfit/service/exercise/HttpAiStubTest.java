package com.shadowfit.service.exercise;

import com.shadowfit.global.observability.CorrelationIds;
import com.shadowfit.global.rpc.RpcException;
import com.shadowfit.global.rpc.RpcStatus;
import com.shadowfit.grpc.StopRequest;
import com.shadowfit.grpc.StopResponse;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/** Spring → AI 호출이 실제 HTTP 로 무엇을 싣고, 상대의 답을 무엇으로 읽는지. */
class HttpAiStubTest {

    private HttpServer server;
    private final AtomicReference<Headers> received = new AtomicReference<>();
    private final AtomicReference<String> path = new AtomicReference<>();
    private volatile Consumer<HttpExchange> reply;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            received.set(exchange.getRequestHeaders());
            path.set(exchange.getRequestURI().getPath());
            exchange.getRequestBody().readAllBytes();
            reply.accept(exchange);
        });
        server.start();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private static void send(HttpExchange exchange, int status, String rpcStatus, byte[] body) {
        try {
            if (rpcStatus != null) {
                exchange.getResponseHeaders().add("X-Rpc-Status", rpcStatus);
            }
            exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private AiStub stub(int port, int worker) {
        return new AiChannelPool("http://127.0.0.1:" + port, "shadowfit-ai:8000", 3, "secret").stub(worker);
    }

    private StopResponse stop(int worker) {
        return stub(server.getAddress().getPort(), worker)
                .stopAnalysis(StopRequest.newBuilder().setSessionId(7).build());
    }

    @Test
    @DisplayName("워커·토큰·시한·cid 를 헤더에 싣고 protobuf 응답을 읽는다")
    void sendsHeadersAndParsesResponse() {
        reply = x -> send(x, 200, null, StopResponse.newBuilder().setSuccess(true).build().toByteArray());

        try (CorrelationIds.Scope ignored = CorrelationIds.withCorrelationId("req-1")) {
            assertThat(stop(2).getSuccess()).isTrue();
        }

        assertThat(path.get()).isEqualTo("/internal/analysis/stop");
        assertThat(received.get().getFirst("X-AI-Worker")).isEqualTo("2");
        assertThat(received.get().getFirst("Authorization")).isEqualTo("Bearer secret");
        assertThat(received.get().getFirst("X-Rpc-Deadline-Ms")).isEqualTo("5000");
        assertThat(received.get().getFirst("X-Request-Id")).isEqualTo("req-1");
        assertThat(received.get().getFirst("Content-Type")).isEqualTo("application/x-protobuf");
    }

    @Test
    @DisplayName("상대가 실은 코드를 그대로 읽는다")
    void statusFromHeader() {
        reply = x -> send(x, 400, "INVALID_ARGUMENT", "나쁜 요청".getBytes());

        RpcException e = catchThrowableOfType(RpcException.class, () -> stop(0));

        assertThat(e.status()).isEqualTo(RpcStatus.INVALID_ARGUMENT);
    }

    @Test
    @DisplayName("코드 없는 404·502·503 은 UNAVAILABLE — 앞단이 낸 오류를 «없는 세션» 으로 읽지 않는다")
    void proxyErrorsAreUnavailable() {
        for (int status : List.of(404, 502, 503)) {
            reply = x -> send(x, status, null, new byte[0]);

            RpcException e = catchThrowableOfType(RpcException.class, () -> stop(0));

            assertThat(e.status()).as("HTTP %d", status).isEqualTo(RpcStatus.UNAVAILABLE);
        }
    }

    @Test
    @DisplayName("연결할 수 없으면 UNAVAILABLE")
    void connectionRefused() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }

        RpcException e = catchThrowableOfType(RpcException.class,
                () -> stub(closedPort, 0).stopAnalysis(StopRequest.getDefaultInstance()));

        assertThat(e.status()).isEqualTo(RpcStatus.UNAVAILABLE);
    }
}
