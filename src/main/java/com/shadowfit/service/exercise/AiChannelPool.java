package com.shadowfit.service.exercise;

import com.shadowfit.global.observability.GrpcCorrelationClientInterceptor;
import com.shadowfit.grpc.ExerciseServiceGrpc;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.stub.MetadataUtils;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * AI 워커로 가는 gRPC 채널 풀 — 채널의 생성·종료와 «어느 워커로 보내나» 를 맡는다 (#637).
 *
 * <p>예전엔 ExerciseAnalysisService 가 이걸 같이 들고 있어서, 세션 흐름만 시험하려 해도 private 필드
 * 다섯 개(스텁 목록 둘·풀 크기·주소·토큰)를 리플렉션으로 바꿔 넣어야 했다. 지금은 이 빈 하나를 갈아 끼운다 —
 * 시험은 {@link #ofStubs} 로 가짜 스텁을 담은 풀을 만든다.
 *
 * <h2>왜 채널이 여러 개인가</h2>
 * 실측(2026-08-26, EC2 격리 테스트): 당시 쓰던 net.devh 의 단일 채널(@GrpcClient) 은 커넥션 하나를 계속 재사용해, AI 서버를
 * 프로세스 여러 개로 띄워도 트래픽이 그중 하나로만 몰렸다. 채널을 라우팅 키(세션 id·종목 id)로 N개 중에서 골라 쓰면
 * 같은 세션의 호출은 계속 같은 워커로 가고, 세션마다는 서로 다른 워커로 흩어진다.
 *
 * <p>풀 크기는 상수가 아니라 {@code ai.channel-pool-size}(= docker-compose 의 AI_WORKER_COUNT 와 같은 소스)다 —
 * entrypoint.sh 가 띄우는 실제 워커 수와 손으로 맞출 필요가 없다(docs/decisions/ai-channel-pool-hardening.md).
 *
 * <p>🔴 채널 i 는 반드시 gRPC 포트 base+i 로 간다. 처음엔 채널 셋을 전부 같은 포트로 만들었는데, AI 를 포트별로
 * 나눈(8585/8586/8587) 뒤 세션 6개가 전부 워커 0 으로 몰렸다(실측 pid=7 6/6).
 *
 * <h2>스텁에 붙는 것</h2>
 * 이 채널은 Spring gRPC 가 만든 것이 아니라 {@code @GlobalClientInterceptor} 가 안 걸린다(#555). 그래서
 * 내부 토큰 헤더와 correlation id 인터셉터를 여기서 직접 붙인다. 데드라인도 여기서 건다 — AI 가 죽지 않고 응답만
 * 안 주면(hang) 데드라인 없이는 콜백이 영영 안 불려 서킷브레이커가 그 호출을 실패로 못 센다. 셋 다 «빠른 ack»
 * 성격의 제어 호출이라 5초로 통일(실측 튜닝 값이 아닌 보수적 기본값). 호출을 시작하다 난 예외는
 * {@link StartFailureClientInterceptor} 가 다시 걸거나 평범한 실패로 바꾼다(#1548).
 */
@Slf4j
@Component
public class AiChannelPool {

    static final long CALL_TIMEOUT_SECONDS = 5;

    // 상태가 없어 인스턴스 하나를 공유해도 안전하다.
    private static final GrpcCorrelationClientInterceptor CORRELATION_INTERCEPTOR = new GrpcCorrelationClientInterceptor();
    private static final StartFailureClientInterceptor START_FAILURE_INTERCEPTOR = new StartFailureClientInterceptor();
    private static final Metadata.Key<String> AUTHORIZATION =
            Metadata.Key.of("Authorization", Metadata.ASCII_STRING_MARSHALLER);

    private final String address; // "static://host:port" — 워커 0 의 주소
    private final int size;
    private final String internalToken;
    private final List<ManagedChannel> channels;
    // 채널당 스텁을 한 번만 만든다 — 호출마다 newStub(channel) 을 새로 짓지 않는다.
    private final List<ExerciseServiceGrpc.ExerciseServiceStub> asyncStubs;
    private final List<ExerciseServiceGrpc.ExerciseServiceBlockingStub> blockingStubs;

    @Autowired
    public AiChannelPool(@Value("${grpc.client.fastapi-client.address}") String address,
                         @Value("${ai.channel-pool-size:3}") int size,
                         @Value("${internal.api.token}") String internalToken) {
        this(address, size, internalToken, openChannels(address, size));
    }

    private AiChannelPool(String address, int size, String internalToken, List<ManagedChannel> channels) {
        this(address, size, internalToken, channels,
                channels.stream().map(ExerciseServiceGrpc::newStub).toList(),
                channels.stream().map(ExerciseServiceGrpc::newBlockingStub).toList());
    }

    private AiChannelPool(String address, int size, String internalToken, List<ManagedChannel> channels,
                          List<ExerciseServiceGrpc.ExerciseServiceStub> asyncStubs,
                          List<ExerciseServiceGrpc.ExerciseServiceBlockingStub> blockingStubs) {
        if (size < 1) {
            throw new IllegalArgumentException("ai.channel-pool-size 는 1 이상이어야 한다: " + size);
        }
        this.address = address;
        this.size = size;
        this.internalToken = internalToken;
        this.channels = channels;
        this.asyncStubs = asyncStubs;
        this.blockingStubs = blockingStubs;
    }

    /**
     * 시험용 — 채널 없이 주어진 스텁으로 풀을 만든다. 스텁 목록이 {@code size} 보다 짧아도 된다: 스텁을 고르지 않는
     * 경로(워커별 재부착 큐잉처럼 인덱스만 쓰는 곳)를 보려고 풀을 키울 때다. 비워 둔 목록은 {@code List.of()}.
     */
    static AiChannelPool ofStubs(String address, int size, String internalToken,
                                 List<ExerciseServiceGrpc.ExerciseServiceStub> asyncStubs,
                                 List<ExerciseServiceGrpc.ExerciseServiceBlockingStub> blockingStubs) {
        return new AiChannelPool(address, size, internalToken, List.of(), asyncStubs, blockingStubs);
    }

    private static List<ManagedChannel> openChannels(String address, int size) {
        List<ManagedChannel> out = new ArrayList<>(size);
        List<String> targets = workerTargets(address, size);
        for (int i = 0; i < size; i++) {
            String target = targets.get(i);
            int colon = target.lastIndexOf(':');
            out.add(ManagedChannelBuilder.forAddress(target.substring(0, colon), Integer.parseInt(target.substring(colon + 1)))
                    .usePlaintext().build());
            log.info("AI gRPC 채널[{}] 초기화 완료 (대상: {})", i, target);
        }
        return List.copyOf(out);
    }

    /**
     * 워커 인덱스별 접속 대상("host:port") 목록.
     *
     * <ul>
     *   <li>기본(compose·운영): 워커가 한 컨테이너 안 다른 포트다 — {@code host:base+i}.</li>
     *   <li>호스트에 {@code {i}} 가 있으면: 워커가 각자 다른 호스트다 — {@code {i}} 를 인덱스로 바꾸고 포트는 그대로.
     *       쿠버네티스에서 워커 하나 = Pod 하나(StatefulSet)일 때 Pod 마다 안정된 이름
     *       ({@code shadowfit-ai-0.shadowfit-ai}, {@code shadowfit-ai-1.shadowfit-ai} …)이 생기는 것을 쓴다
     *       (infra/k8s-lab/stage2). 한 Service 이름 뒤에서는 «포트 base+i → Pod i» 를 고정할 수 없어서다.</li>
     * </ul>
     *
     * ⚠️ Claude 선택(사용자 미확정, 2026-12-17): 새 설정 키를 만들지 않고 기존 주소 안의 {@code {i}} 자리표시로 고른다 —
     * 설정 한 줄(AI_SERVER_HOST)만 바꾸면 되고, 자리표시가 없는 기존 값은 동작이 그대로다.
     */
    static List<String> workerTargets(String address, int size) {
        String hostPort = address.replaceFirst("^static://", "");
        int colon = hostPort.lastIndexOf(':');
        String host = hostPort.substring(0, colon);
        int basePort = Integer.parseInt(hostPort.substring(colon + 1));
        boolean perHost = host.contains("{i}");
        List<String> out = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            out.add(perHost ? host.replace("{i}", Integer.toString(i)) + ":" + basePort : host + ":" + (basePort + i));
        }
        return List.copyOf(out);
    }

    /** 워커 수. 워커 인덱스는 0 이상 이 값 미만이다. */
    public int size() {
        return size;
    }

    /** 라우팅 키(세션 id·종목 id, 또는 이미 고른 워커 인덱스)가 가는 워커. 인덱스를 넣으면 그대로 나온다. */
    public int indexFor(long routingKey) {
        return Math.floorMod(routingKey, size);
    }

    /**
     * 세션이 붙은 워커 — 기록된 배정(ai_instance_endpoint)이 있으면 그것, 없으면 세션 id 해시(ai-sticky-routing.md §5-2 ㄴ).
     */
    public int workerFor(long sessionId, String recordedEndpoint) {
        return AiWorkerEndpoints.indexOf(address, size, sessionId, recordedEndpoint);
    }

    /** 인증 헤더·cid·데드라인을 붙인 비동기 스텁. */
    public ExerciseServiceGrpc.ExerciseServiceStub asyncStub(long routingKey) {
        return asyncStubs.get(indexFor(routingKey))
                .withInterceptors(START_FAILURE_INTERCEPTOR, // 맨 앞이 채널에 가장 가깝다
                        MetadataUtils.newAttachHeadersInterceptor(authHeader()), CORRELATION_INTERCEPTOR)
                .withDeadlineAfter(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    /**
     * 블로킹 스텁. 데드라인이 특히 중요하다 — 없으면 AI 가 hang 했을 때 발행기 스레드가 무한정 잡혀 폴링 자체가 멈춘다.
     */
    public ExerciseServiceGrpc.ExerciseServiceBlockingStub blockingStub(long routingKey) {
        return blockingStubs.get(indexFor(routingKey))
                .withInterceptors(START_FAILURE_INTERCEPTOR, // 맨 앞이 채널에 가장 가깝다
                        MetadataUtils.newAttachHeadersInterceptor(authHeader()), CORRELATION_INTERCEPTOR)
                .withDeadlineAfter(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    private Metadata authHeader() {
        Metadata header = new Metadata();
        header.put(AUTHORIZATION, "Bearer " + internalToken);
        return header;
    }

    /**
     * 컨텍스트 종료 때 채널을 닫는다 — 없으면 채널이 쥔 커넥션·스레드가 프로세스 종료에만 기댄다. shutdownNow() 인 이유:
     * 앱 컨텍스트가 이미 내려가는 중이라 우아하게 끝날 때까지 기다려 줄 대상이 없다. stopAnalysis 의 동기 호출이 걸려
     * 있다면 데드라인(5초)까지 막느니 즉시 끊는 편이 종료를 안 늘린다.
     */
    @PreDestroy
    void shutdown() {
        for (int i = 0; i < channels.size(); i++) {
            ManagedChannel ch = channels.get(i);
            ch.shutdownNow();
            try {
                if (!ch.awaitTermination(3, TimeUnit.SECONDS)) {
                    log.warn("AI gRPC 채널[{}] 3초 내 종료 안 됨 — 그냥 넘어간다", i);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                log.warn("AI gRPC 채널[{}] 종료 대기 중 인터럽트", i);
            }
        }
        log.info("AI gRPC 채널 풀 {}개 종료 완료", channels.size());
    }
}
