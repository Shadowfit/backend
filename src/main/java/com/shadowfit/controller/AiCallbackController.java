package com.shadowfit.controller;

import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.MessageLite;
import com.google.protobuf.Parser;
import com.shadowfit.global.observability.CallCancellation;
import com.shadowfit.global.observability.CorrelationIds;
import com.shadowfit.global.rpc.AiCallbackExecutorConfig;
import com.shadowfit.global.rpc.RpcException;
import com.shadowfit.global.rpc.RpcHeaders;
import com.shadowfit.global.rpc.RpcStatus;
import com.shadowfit.grpc.ExtractRequest;
import com.shadowfit.grpc.FeedbackBatchRequest;
import com.shadowfit.grpc.PoseDataBatchRequest;
import com.shadowfit.grpc.RejectedAttemptRequest;
import com.shadowfit.grpc.SessionCompleteRequest;
import com.shadowfit.service.exercise.AiCallbackService;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/** AI → Spring 콜백 — {@code POST /internal/ai/*}, protobuf 본문(ADR-0015). 처리는 {@link AiCallbackService} 가 한다. */
@Hidden
@RestController
@RequestMapping("/internal/ai")
public class AiCallbackController {

    private final AiCallbackService service;
    private final ExecutorService executor;
    private final MeterRegistry registry;
    private final Map<String, AtomicInteger> inflight = new ConcurrentHashMap<>();

    public AiCallbackController(AiCallbackService service,
                                @Qualifier("aiCallbackExecutor") ExecutorService executor,
                                MeterRegistry registry) {
        this.service = service;
        this.executor = executor;
        this.registry = registry;
    }

    @PostMapping("/pose-batch")
    public CompletableFuture<ResponseEntity<byte[]>> poseBatch(
            @RequestBody byte[] body, @RequestHeader(value = RpcHeaders.DEADLINE_MS, required = false) Long deadlineMs) {
        return handle("SavePoseDataBatch", body, deadlineMs, PoseDataBatchRequest.parser(), service::savePoseDataBatch);
    }

    @PostMapping("/complete")
    public CompletableFuture<ResponseEntity<byte[]>> complete(
            @RequestBody byte[] body, @RequestHeader(value = RpcHeaders.DEADLINE_MS, required = false) Long deadlineMs) {
        return handle("CompleteAnalysis", body, deadlineMs, SessionCompleteRequest.parser(), service::completeAnalysis);
    }

    @PostMapping("/feedback-batch")
    public CompletableFuture<ResponseEntity<byte[]>> feedbackBatch(
            @RequestBody byte[] body, @RequestHeader(value = RpcHeaders.DEADLINE_MS, required = false) Long deadlineMs) {
        return handle("ReportFeedbackBatch", body, deadlineMs, FeedbackBatchRequest.parser(), service::reportFeedbackBatch);
    }

    @PostMapping("/rejected-attempt")
    public CompletableFuture<ResponseEntity<byte[]>> rejectedAttempt(
            @RequestBody byte[] body, @RequestHeader(value = RpcHeaders.DEADLINE_MS, required = false) Long deadlineMs) {
        return handle("SaveRejectedAttempt", body, deadlineMs, RejectedAttemptRequest.parser(), service::saveRejectedAttempt);
    }

    @PostMapping("/reference-poses")
    public CompletableFuture<ResponseEntity<byte[]>> referencePoses(
            @RequestBody byte[] body, @RequestHeader(value = RpcHeaders.DEADLINE_MS, required = false) Long deadlineMs) {
        return handle("ExtractReferenceData", body, deadlineMs, ExtractRequest.parser(), service::extractReferenceData);
    }

    private <T> CompletableFuture<ResponseEntity<byte[]>> handle(
            String rpc, byte[] body, Long deadlineMs, Parser<T> parser, Function<T, ? extends MessageLite> work) {
        T request;
        try {
            request = parser.parseFrom(body);
        } catch (InvalidProtocolBufferException e) {
            throw new RpcException(RpcStatus.INVALID_ARGUMENT, "본문을 읽지 못했습니다", e);
        }
        // 시한은 도착한 때부터 센다 — 풀에서 기다린 시간도 호출자가 기다린 시간이다.
        Long deadline = deadlineMs == null ? null : System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(deadlineMs);
        AtomicInteger running = inflight.computeIfAbsent(rpc, this::gauge);
        running.incrementAndGet();
        CompletableFuture<ResponseEntity<byte[]>> result = new CompletableFuture<>();
        executor.execute(CorrelationIds.wrap(() -> {
            try (CallCancellation.Scope ignored = CallCancellation.withDeadline(deadline)) {
                byte[] response = work.apply(request).toByteArray();
                result.complete(ResponseEntity.ok().header(HttpHeaders.CONTENT_TYPE, RpcHeaders.CONTENT_TYPE).body(response));
            } catch (Throwable t) {
                result.completeExceptionally(t);
            } finally {
                running.decrementAndGet();
            }
        }));
        return result;
    }

    private AtomicInteger gauge(String rpc) {
        AtomicInteger counter = new AtomicInteger();
        Gauge.builder("shadowfit.rpc.server.inflight", counter, AtomicInteger::get)
                .description("AI 콜백 처리 중 호출 수(대기 포함)")
                .tag("method", rpc)
                .register(registry);
        return counter;
    }

    @ExceptionHandler(RpcException.class)
    public ResponseEntity<byte[]> failed(RpcException e) {
        return ResponseEntity.status(e.status().httpStatus())
                .header(RpcHeaders.STATUS, e.status().name())
                .header(HttpHeaders.CONTENT_TYPE, "text/plain; charset=utf-8")
                .body(e.getMessage().getBytes(StandardCharsets.UTF_8));
    }
}
