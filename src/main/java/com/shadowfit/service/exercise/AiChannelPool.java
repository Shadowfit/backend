package com.shadowfit.service.exercise;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * AI 워커별 호출 창구. 주소는 하나(ai-nginx)이고 워커는 {@code X-AI-Worker} 헤더로 고른다 — 앱의 프레임 경로와 같은 규칙이다.
 * {@code ai.worker-address} 는 호출에 쓰지 않고 «이 세션은 어느 워커» 를 DB 에 남기는 이름으로만 쓴다(AiWorkerEndpoints).
 */
@Slf4j
@Component
public class AiChannelPool {

    /** 호출 하나의 상한. gRPC 때의 데드라인 값 그대로다. */
    static final long CALL_TIMEOUT_SECONDS = 5;

    private final String workerAddress;
    private final int size;
    private final List<AiStub> stubs;

    @Autowired
    public AiChannelPool(@Value("${ai.base-url}") String baseUrl,
                         @Value("${ai.worker-address}") String workerAddress,
                         @Value("${ai.channel-pool-size:3}") int size,
                         @Value("${internal.api.token}") String internalToken) {
        this(workerAddress, size, httpStubs(baseUrl, size, internalToken));
        log.info("AI 호출 대상: {} (워커 {}개, X-AI-Worker 라우팅)", baseUrl, size);
    }

    private AiChannelPool(String workerAddress, int size, List<AiStub> stubs) {
        if (size < 1) {
            throw new IllegalArgumentException("ai.channel-pool-size 는 1 이상이어야 한다: " + size);
        }
        this.workerAddress = workerAddress;
        this.size = size;
        this.stubs = stubs;
    }

    /** 시험용 — 워커별 가짜를 넣는다. */
    static AiChannelPool ofStubs(String workerAddress, int size, List<AiStub> stubs) {
        return new AiChannelPool(workerAddress, size, stubs);
    }

    private static List<AiStub> httpStubs(String baseUrl, int size, String internalToken) {
        Duration timeout = Duration.ofSeconds(CALL_TIMEOUT_SECONDS);
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(timeout)
                .build());
        factory.setReadTimeout(timeout);
        RestClient client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
        List<AiStub> out = new ArrayList<>(Math.max(size, 0));
        for (int i = 0; i < size; i++) {
            out.add(new HttpAiStub(client, i, internalToken, timeout.toMillis()));
        }
        return List.copyOf(out);
    }

    public int size() {
        return size;
    }

    public int indexFor(long routingKey) {
        return Math.floorMod(routingKey, size);
    }

    public int workerFor(long sessionId, String recordedEndpoint) {
        return AiWorkerEndpoints.indexOf(workerAddress, size, sessionId, recordedEndpoint);
    }

    public AiStub stub(long routingKey) {
        return stubs.get(indexFor(routingKey));
    }
}
