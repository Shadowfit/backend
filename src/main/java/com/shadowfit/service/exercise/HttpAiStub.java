package com.shadowfit.service.exercise;

import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.MessageLite;
import com.google.protobuf.Parser;
import com.shadowfit.global.observability.CorrelationIds;
import com.shadowfit.global.rpc.RpcException;
import com.shadowfit.global.rpc.RpcHeaders;
import com.shadowfit.global.rpc.RpcStatus;
import com.shadowfit.grpc.AnalyzeRequest;
import com.shadowfit.grpc.AnalyzeResponse;
import com.shadowfit.grpc.ExtractRequest;
import com.shadowfit.grpc.ExtractResponse;
import com.shadowfit.grpc.ReattachRequest;
import com.shadowfit.grpc.ReattachResponse;
import com.shadowfit.grpc.StopRequest;
import com.shadowfit.grpc.StopResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;

/** {@code POST /internal/analysis/*} — protobuf 본문, ai-nginx 가 {@code X-AI-Worker} 로 워커를 고른다(ADR-0015). */
class HttpAiStub implements AiStub {

    private final RestClient client;
    private final int workerIndex;
    private final String internalToken;
    private final long deadlineMillis;

    HttpAiStub(RestClient client, int workerIndex, String internalToken, long deadlineMillis) {
        this.client = client;
        this.workerIndex = workerIndex;
        this.internalToken = internalToken;
        this.deadlineMillis = deadlineMillis;
    }

    @Override
    public AnalyzeResponse startAnalysis(AnalyzeRequest request) {
        return call("start", request, AnalyzeResponse.parser());
    }

    @Override
    public ReattachResponse reattachAnalysis(ReattachRequest request) {
        return call("reattach", request, ReattachResponse.parser());
    }

    @Override
    public StopResponse stopAnalysis(StopRequest request) {
        return call("stop", request, StopResponse.parser());
    }

    @Override
    public ExtractResponse extractReferenceData(ExtractRequest request) {
        return call("extract-reference", request, ExtractResponse.parser());
    }

    private <T> T call(String path, MessageLite request, Parser<T> parser) {
        String cid = CorrelationIds.current();
        String correlationId = cid != null ? cid : CorrelationIds.newTaskId("rpc");
        try {
            return client.post()
                    .uri("/internal/analysis/" + path)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + internalToken)
                    .header(HttpHeaders.CONTENT_TYPE, RpcHeaders.CONTENT_TYPE)
                    .header(RpcHeaders.AI_WORKER, Integer.toString(workerIndex))
                    .header(RpcHeaders.DEADLINE_MS, Long.toString(deadlineMillis))
                    .header(CorrelationIds.HTTP_HEADER, correlationId)
                    .body(request.toByteArray())
                    .exchange((req, res) -> {
                        byte[] body = res.getBody().readAllBytes();
                        int status = res.getStatusCode().value();
                        if (status != 200) {
                            throw new RpcException(statusOf(status, res.getHeaders().getFirst(RpcHeaders.STATUS)),
                                    new String(body, 0, Math.min(body.length, 300), StandardCharsets.UTF_8));
                        }
                        return parse(parser, body);
                    });
        } catch (ResourceAccessException e) {
            RpcStatus status = isTimeout(e) ? RpcStatus.DEADLINE_EXCEEDED : RpcStatus.UNAVAILABLE;
            throw new RpcException(status, String.valueOf(e.getMessage()), e);
        }
    }

    private static <T> T parse(Parser<T> parser, byte[] body) throws IOException {
        try {
            return parser.parseFrom(body);
        } catch (InvalidProtocolBufferException e) {
            throw new RpcException(RpcStatus.INTERNAL, "응답을 읽지 못했습니다", e);
        }
    }

    /** 상대가 코드를 실었으면 그것, 아니면(앞단이 낸 오류) HTTP 상태로 가른다. */
    static RpcStatus statusOf(int httpStatus, String header) {
        if (header != null) {
            for (RpcStatus s : RpcStatus.values()) {
                if (s.name().equals(header)) {
                    return s;
                }
            }
        }
        return switch (httpStatus) {
            case 401 -> RpcStatus.UNAUTHENTICATED;
            case 403 -> RpcStatus.PERMISSION_DENIED;
            case 404, 502, 503 -> RpcStatus.UNAVAILABLE;
            case 429 -> RpcStatus.RESOURCE_EXHAUSTED;
            case 504 -> RpcStatus.DEADLINE_EXCEEDED;
            default -> RpcStatus.INTERNAL;
        };
    }

    private static boolean isTimeout(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof HttpTimeoutException) {
                return true;
            }
        }
        return false;
    }
}
