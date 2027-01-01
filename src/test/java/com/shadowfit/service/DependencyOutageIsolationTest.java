package com.shadowfit.service;

import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.model.notification.NotificationType;
import com.shadowfit.model.outbox.DispatchOutcome;
import com.shadowfit.model.outbox.OutboxEvent;
import com.shadowfit.model.outbox.OutboxEventType;
import com.shadowfit.model.outbox.OutboxStatus;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.repository.member.PasswordResetCodeRepository;
import com.shadowfit.repository.outbox.OutboxEventRepository;
import com.shadowfit.service.dispatch.OutboxPublisher;
import com.shadowfit.service.exercise.AnalysisStopService;
import com.shadowfit.service.member.MemberPurgeOutboxPublisher;
import com.shadowfit.service.member.PasswordResetMailer;
import com.shadowfit.service.notification.push.PushDispatchStore;
import com.shadowfit.service.notification.push.PushOutboxPublisher;
import com.shadowfit.service.notification.push.PushTarget;
import com.shadowfit.service.photo.FeedPhotoStorage;
import com.shadowfit.service.llm.GeminiClient;
import com.shadowfit.service.llm.GeminiProperties;
import com.shadowfit.service.llm.LlmRequest;
import com.shadowfit.service.llm.LlmTransportException;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.task.TaskExecutor;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 외부 서비스가 «연결은 받고 답을 안 하는» 상태일 때 관계없는 기능이 기다리는가 (#1479, docs/49-dependency-outage.md).
 * 연결 거부는 바로 실패해서 이 문제가 안 드러난다 — 그래서 답하지 않는 소켓을 상대로 쓴다.
 */
@SpringBootTest(properties = {
        "scheduling.enabled=false",
        "management.health.mail.enabled=false",
        "password-reset.mail-from=no-reply@example.test",
        // 운영은 메일 10초·푸시 5초다. 시험이 오래 걸리지 않게 줄였다 — 보는 것은 «기다리나» 이지 초가 아니다.
        "spring.mail.properties.mail.smtp.timeout=" + DependencyOutageIsolationTest.MAIL_TIMEOUT_MS,
        "push.expo.timeout-seconds=1",
        // 시험용 yml 에는 서킷 설정이 없다. 운영 application.yml 의 값.
        "resilience4j.circuitbreaker.instances.expoPush.sliding-window-size=10",
        "resilience4j.circuitbreaker.instances.expoPush.minimum-number-of-calls=5",
        "resilience4j.circuitbreaker.instances.expoPush.failure-rate-threshold=50",
        "resilience4j.circuitbreaker.instances.expoPush.ignore-exceptions=com.shadowfit.service.notification.push.ExpoPushRejectedException",
        "spring.task.execution.pool.core-size=8",
        "spring.task.execution.pool.max-size=16",
        "spring.task.execution.pool.queue-capacity=100"
})
@DisplayName("외부 서비스가 답하지 않을 때 관계없는 기능")
class DependencyOutageIsolationTest {

    static final int MAIL_TIMEOUT_MS = 3000;
    private static final int ASYNC_CORE = 8;
    private static final SilentServer SILENT = new SilentServer();

    @DynamicPropertySource
    static void silentServer(DynamicPropertyRegistry registry) {
        registry.add("spring.mail.host", () -> "127.0.0.1");
        registry.add("spring.mail.port", SILENT::port);
        registry.add("push.expo.url", () -> "http://127.0.0.1:" + SILENT.port() + "/push");
    }

    @Autowired private PasswordResetMailer mailer;
    @Autowired @Qualifier("applicationTaskExecutor") private TaskExecutor analysisExecutor;
    @Autowired private MemberRepository memberRepository;
    @Autowired private PasswordResetCodeRepository codeRepository;
    @Autowired private OutboxPublisher publisher;
    @Autowired private PushOutboxPublisher pushPublisher;
    @Autowired private MemberPurgeOutboxPublisher purgePublisher;
    @Autowired private OutboxEventRepository outboxRepository;
    @MockitoBean private AnalysisStopService analysisStopService;
    @MockitoBean private PushDispatchStore pushDispatchStore;
    @MockitoBean private FeedPhotoStorage feedPhotoStorage;

    @AfterEach
    void clean() {
        SILENT.dropConnections();
        outboxRepository.deleteAll();
        codeRepository.deleteAll();
        memberRepository.deleteAll();
    }

    @Test
    @DisplayName("메일 서버가 멈춰도 운동 시작의 분석 요청은 바로 나간다")
    void hungMailDoesNotDelayAnalysisStart() throws Exception {
        for (int i = 0; i < ASYNC_CORE; i++) {
            String email = "hung-mail-" + i + "@example.test";
            memberRepository.save(Member.builder().email(email).username("hung" + i).password("x").role(UserRole.USER).build());
            mailer.issue(email);
        }
        SILENT.awaitConnections(1);

        // AnalysisRequestSender 가 쓰는 풀이다(@Async("applicationTaskExecutor")).
        CountDownLatch started = new CountDownLatch(1);
        long from = System.nanoTime();
        analysisExecutor.execute(started::countDown);

        assertThat(started.await(MAIL_TIMEOUT_MS * 3L, TimeUnit.MILLISECONDS)).isTrue();
        assertThat(millisSince(from)).as("분석 요청이 메일을 기다린 시간(ms)").isLessThan(MAIL_TIMEOUT_MS / 3);
    }

    @Test
    @DisplayName("푸시 서버가 멈춰도 운동 종료 알림은 기다리지 않고, 푸시는 잃지 않는다")
    void hungPushDoesNotDelayStop() throws Exception {
        when(pushDispatchStore.load(anyLong())).thenAnswer(call -> Optional.of(
                new PushTarget(call.getArgument(0), NotificationType.NUDGE, "철수", null, List.of("ExponentPushToken[a]"))));
        when(analysisStopService.stop(anyLong(), anyBoolean())).thenReturn(DispatchOutcome.SENT);
        for (long id = 1; id <= 10; id++) {
            outboxRepository.saveAndFlush(OutboxEvent.pushNotification(id, "cid-push"));
        }
        outboxRepository.saveAndFlush(OutboxEvent.stopAnalysis(1L, "cid-stop"));

        CompletableFuture<Void> push = CompletableFuture.runAsync(pushPublisher::dispatchPending);
        SILENT.awaitConnections(1);
        long from = System.nanoTime();
        publisher.dispatchPending();

        assertThat(millisSince(from)).as("종료 알림 차선이 한 바퀴 도는 시간(ms) — 푸시 한 건의 제한 시간은 1초").isLessThan(1_000);
        assertThat(push).as("그동안 푸시는 아직 붙잡혀 있어야 시험이 뜻을 갖는다").isNotDone();
        verify(analysisStopService).stop(1L, false);

        push.get(20, TimeUnit.SECONDS);
        assertThat(outboxRepository.findAll()).filteredOn(e -> e.getEventType() == OutboxEventType.PUSH_NOTIFICATION)
                .as("답이 없던 푸시는 버리지 않고 다시 보낸다").hasSize(10)
                .allMatch(e -> e.getStatus() == OutboxStatus.PENDING)
                .filteredOn(e -> e.getRetryCount() == 1).as("한 번에 집은 묶음").hasSize(6);
    }

    @Test
    @DisplayName("탈퇴 회원의 사진 삭제가 멈춰도 운동 종료 알림은 기다리지 않고, 삭제는 끝까지 된다")
    void hungPurgeDoesNotDelayStop() throws Exception {
        CountDownLatch deleting = new CountDownLatch(1), release = new CountDownLatch(1);
        doAnswer(call -> {
            deleting.countDown();
            assertThat(release.await(20, TimeUnit.SECONDS)).isTrue();
            return null;
        }).when(feedPhotoStorage).deleteOrThrow(anyString());
        when(analysisStopService.stop(anyLong(), anyBoolean())).thenReturn(DispatchOutcome.SENT);
        outboxRepository.saveAndFlush(OutboxEvent.purgeMemberData(1L, "{\"photos\":[\"a.jpg\"]}", "cid-purge"));
        outboxRepository.saveAndFlush(OutboxEvent.stopAnalysis(1L, "cid-stop"));

        CompletableFuture<Void> purge = CompletableFuture.runAsync(purgePublisher::dispatchPending);
        assertThat(deleting.await(10, TimeUnit.SECONDS)).as("삭제가 붙잡혀야 시험이 뜻을 갖는다").isTrue();
        long from = System.nanoTime();
        CompletableFuture.runAsync(publisher::dispatchPending).get(10, TimeUnit.SECONDS);

        assertThat(millisSince(from)).as("종료 알림 차선이 한 바퀴 도는 시간(ms)").isLessThan(1_000);
        assertThat(purge).isNotDone();
        verify(analysisStopService).stop(1L, false);

        release.countDown();
        purge.get(20, TimeUnit.SECONDS);
        assertThat(outboxRepository.findAll()).hasSize(2).allMatch(e -> e.getStatus() == OutboxStatus.SENT);
    }

    @Test
    @DisplayName("Gemini 가 답하지 않으면 «거절» 이 아니라 «다시 해 볼 실패» 로 본다")
    void hungGeminiIsRetryable() {
        GeminiProperties properties = new GeminiProperties();
        properties.setApiKey("test-key");
        properties.setBaseUrl("http://127.0.0.1:" + SILENT.port());
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setReadTimeout(Duration.ofMillis(300));
        GeminiClient client = new GeminiClient(RestClient.builder().requestFactory(factory).build(), properties,
                CircuitBreakerRegistry.ofDefaults());

        assertThatThrownBy(() -> client.generate(new LlmRequest("지시", "{}", Map.of("type", "object"), 0.2)))
                .isInstanceOf(LlmTransportException.class);
    }

    private static long millisSince(long from) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - from);
    }

    /** 연결은 받고 아무 답도 하지 않는다. */
    private static final class SilentServer {
        private final ServerSocket server;
        private final Queue<Socket> open = new ConcurrentLinkedQueue<>();

        SilentServer() {
            try {
                server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            Thread.ofPlatform().daemon().start(() -> {
                while (true) {
                    try {
                        open.add(server.accept());
                    } catch (IOException e) {
                        return;
                    }
                }
            });
        }

        int port() {
            return server.getLocalPort();
        }

        void awaitConnections(int count) throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (open.size() < count) {
                assertThat(System.nanoTime()).as("멈춘 서버까지 연결이 와야 시험이 뜻을 갖는다").isLessThan(deadline);
                Thread.sleep(20);
            }
        }

        void dropConnections() {
            for (Socket s; (s = open.poll()) != null; ) {
                try {
                    s.close();
                } catch (IOException ignored) {
                    // 이미 닫힘
                }
            }
        }
    }
}
