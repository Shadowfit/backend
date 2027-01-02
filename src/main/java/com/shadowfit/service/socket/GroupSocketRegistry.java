package com.shadowfit.service.socket;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 그룹 id → 이 인스턴스가 들고 있는 로컬 WebSocket 세션 집합. 단일 인스턴스 전제라
 * 이 이상의 것(어느 인스턴스가 누굴 들고 있는지)은 필요 없다 — 다중 인스턴스로 갈 때
 * Redis 패턴 구독으로 이 자리를 대체/확장한다.
 *
 * <p><b>회원 인덱스(1:1 전달, social-cheer-and-group-feed.md §4-1 #7)</b>. 같은 세션들을
 * {@code memberId} 로도 찾는다 — 재촉처럼 «이 사람에게만» 보내야 하는 프레임을 그 회원이 붙어
 * 있는 그룹 연결로 밀기 위해서다(그룹 채널에 실으면 전원에게 보이는 §3-C ① 문제). 새 연결
 * 종류를 만들지 않고 기존 그룹 연결을 재사용하기로 했으므로(2026-09-12 confirm) «접속 중» 은
 * <b>어느 모임 화면이든 보고 있을 때</b> 다 — 홈 화면·앱만 켜둔 상태엔 실시간 전달이 없고 그
 * 자리는 푸시(#9)가 맡는다. 세션 하나 = Entry 하나(데코레이터·전용 스레드 공유)이고 두 인덱스가
 * 같은 Entry 를 가리키므로 순서·상한이 한 곳에서 지켜진다.
 *
 * <p><b>느린 소비자 격리(#623)</b>. 예전에는 {@code broadcast()}가 그룹 세션을 순차
 * for-loop로 돌며 세션마다 동기 {@code sendMessage()}를 불렀다 — 느린 멤버 하나가
 * OS 수신 버퍼를 못 비우면 그 send가 블록되고, {@code GroupEventService.publish()}가
 * {@code @Transactional} 커밋 후 콜백에서 이 broadcast를 동기 호출하므로 발행자 세션의
 * 다음 메시지 처리(및 같은 그룹의 나머지 멤버 전달)까지 같이 밀렸다. 지금은:
 * <ol>
 *   <li>세션마다 {@link ConcurrentWebSocketSessionDecorator}로 감싸 전송 시간·버퍼
 *       상한을 둔다 — 값은 Spring이 STOMP 브로드캐스트({@code SubProtocolWebSocketHandler})
 *       에 쓰는 기본값(10s / 512KB)을 그대로 가져왔다. 이 프로젝트에 맞춘 실측 임계값이
 *       아니라 "느린 소비자를 무한정 봐주지 않는다"는 상한선일 뿐이다.
 *   <li>세션마다 전용 단일 스레드로 전송을 넘긴다 — 느린 세션의 블로킹이 그 세션의
 *       전용 스레드에만 갇히고, 발행자 스레드와 다른 세션으로는 새지 않는다.
 * </ol>
 * <b>트레이드오프</b>: 연결마다 스레드 하나를 상시 점유한다(스레드-커넥션 비율 1:1).
 * 그룹 규모가 지금(단일 인스턴스, 소규모)보다 훨씬 커지면 이 자체가 새 캐파시티
 * 질문이 된다 — 그때는 공유 스레드풀 + 세션별 큐로 바꾸는 편이 맞다.
 *
 * <p><b>대기열 상한(무제한 큐 방지)</b>. {@link Executors#newSingleThreadExecutor()}의 기본
 * 큐({@code LinkedBlockingQueue})는 무제한이라, 느린 세션은 전송이 밀릴수록 대기 중인
 * broadcast 작업이 힙에 계속 쌓인다({@code SEND_TIME_LIMIT_MS}는 "보내기 시작한" 전송에만
 * 적용되고, 아직 실행을 못 잡은 큐 항목은 그 상한 밖이다). 그래서 유한 큐({@code
 * LinkedBlockingQueue}, capacity {@link #QUEUE_CAPACITY})로 바꾸고 포화 시 거부 정책을 둔다.
 *
 * <p>⚠️ 처음엔 대기 자리를 아예 안 두려 했다({@code SynchronousQueue}) — 그런데
 * {@code GroupWebSocketReconnectRecoveryIntegrationTest}가 실측으로 그 전제를 깼다: 같은
 * 세션(발행자 자신)에게 온 REP_COMPLETED 3건이 반복문으로 연달아 도착하는 것만으로도, 앞
 * 전송이 끝나기 전에 다음 broadcast가 오는 게(수백ms 이내) 실제로 일어난다 — "그룹 이벤트는
 * 사람 행동 빈도라 거의 안 겹친다"는 가정이 이 이벤트 타입(운동 중 rep 완료, 초 단위가 아니라
 * 그보다 촘촘할 수 있음)에는 안 맞았다. 그래서 {@link #QUEUE_CAPACITY}는 "얼마가 안전한
 * 상한인가"를 실측한 값이 아니라, 이 테스트가 이미 요구하는 버스트를 깨지 않을 만큼의
 * 여유(3건보다 넉넉히 위)를 둔 것뿐이다 — 대기열 깊이 자체의 근거는 없다는 걸 명시한다.
 * 이 큐도 채워지면(진짜로 오래 못 따라오는 세션) 거부되고 그 세션은 정리된다
 * ({@code broadcast()}의 {@code RejectedExecutionException} 처리). 동시 연결 수 자체의
 * 상한은 이 변경의 범위 밖이다 — 그건 이 문서 위쪽이 이미 "다음 캐파시티 질문"으로 남겨둔
 * 것과 같은 미해결 사안이다.
 */
@Slf4j
@Component
public class GroupSocketRegistry {

    private static final int SEND_TIME_LIMIT_MS = 10_000;
    private static final int BUFFER_SIZE_LIMIT_BYTES = 512 * 1024;
    // 실측값 아님 — 위 클래스 javadoc "대기열 상한" 참고. 이미 검증된 버스트(3건, 반복 테스트)를
    // 안 깨는 선에서 여유를 둔 것뿐이다.
    private static final int QUEUE_CAPACITY = 32;

    private record Entry(ConcurrentWebSocketSessionDecorator session, ExecutorService executor,
                         Long groupId, Long memberId, Instant tokenIssuedAt) {
    }

    private final GroupSocketAccess access;

    private final Map<Long, Map<String, Entry>> sessionsByGroup = new ConcurrentHashMap<>();
    private final Map<Long, Map<String, Entry>> sessionsByMember = new ConcurrentHashMap<>();

    /**
     * docs/decisions/group-websocket-heartbeat.md §6 — heartbeat 도입 전, "비정상 종료를
     * 감지하는 데 실제로 얼마나 걸리는가"를 실측하기 위한 게이지. deregister()가 불릴 때만
     * 줄어들므로, TCP만으로 감지되는 시간(§9-3의 "60~120초 사이 어딘가")을 이 값이 베이스라인으로
     * 돌아오는 시점으로 직접 관측할 수 있다.
     */
    public GroupSocketRegistry(MeterRegistry registry, GroupSocketAccess access) {
        this.access = access;
        Gauge.builder("shadowfit.group.ws.active.sessions", this, GroupSocketRegistry::totalSessionCount)
                .description("이 인스턴스가 들고 있는 그룹 WebSocket 활성 세션 수(전체 그룹 합산)")
                .register(registry);
    }

    private double totalSessionCount() {
        return sessionsByGroup.values().stream().mapToInt(Map::size).sum();
    }

    public void register(Long groupId, Long memberId, Instant tokenIssuedAt, WebSocketSession session) {
        Entry entry = new Entry(
                new ConcurrentWebSocketSessionDecorator(session, SEND_TIME_LIMIT_MS, BUFFER_SIZE_LIMIT_BYTES),
                newBoundedSingleThreadExecutor(), groupId, memberId, tokenIssuedAt);
        // 회원 인덱스가 먼저다 — 그룹에 먼저 보이면 그 사이 전송 실패로 정리된 세션이 회원 인덱스에 뒤늦게
        // 들어가고, 그룹에는 이미 없어 deregister 도 못 치운다.
        addTo(sessionsByMember, memberId, session.getId(), entry);
        addTo(sessionsByGroup, groupId, session.getId(), entry);
    }

    // Executors.newSingleThreadExecutor()와 동일(스레드 1개)하되 큐가 무제한이 아니다 — 위 클래스
    // javadoc "대기열 상한" 참고.
    private static ExecutorService newBoundedSingleThreadExecutor() {
        return new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(QUEUE_CAPACITY));
    }

    public void deregister(Long groupId, WebSocketSession session) {
        Map<String, Entry> sessions = sessionsByGroup.get(groupId);
        if (sessions == null) {
            return;
        }
        Entry entry = sessions.get(session.getId());
        if (entry != null) {
            removeFrom(sessionsByGroup, groupId, session.getId(), entry);
            removeFrom(sessionsByMember, entry.memberId(), session.getId(), entry);
            entry.executor().shutdownNow();
        }
    }

    public void broadcast(Long groupId, String json) {
        dispatch(sessionsByGroup.get(groupId), json);
    }

    /**
     * 이 회원이 붙어 있는 세션 전부(모임 화면을 여러 개 띄웠으면 그 수만큼)에만 보낸다. 안 붙어
     * 있으면 조용히 끝 — 저장이 원천이라 못 보낸 것은 유실이 아니다(알림함·푸시가 남아 있다).
     */
    public void sendToMember(Long memberId, String json) {
        dispatch(sessionsByMember.get(memberId), json);
    }

    /** 이 회원의 연결을 전부 끊는다 — 정지(문서 40 R4). 다시 붙으려 하면 핸드셰이크가 막는다. */
    public void disconnectMember(Long memberId) {
        disconnect(sessionsByMember.get(memberId), null);
    }

    /**
     * 커밋된 뒤에 이 회원의 «이 모임» 연결만 끊는다 — 모임 나가기. 다른 모임 연결은 그대로 둔다.
     * 먼저 끊으면 바로 다시 붙을 때 핸드셰이크가 아직 «멤버» 를 보고, 롤백되면 멀쩡한 회원만 끊긴다.
     */
    public void disconnectFromGroupAfterCommit(Long groupId, Long memberId) {
        afterCommit(() -> disconnect(sessionsByMember.get(memberId), groupId));
    }

    /** 커밋된 뒤에 이 회원의 연결을 전부 끊는다 — 회원 탈퇴. */
    public void disconnectMemberAfterCommit(Long memberId) {
        afterCommit(() -> disconnectMember(memberId));
    }

    private static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }

    /** {@code groupId} 가 null 이면 전부. */
    private void disconnect(Map<String, Entry> sessions, Long groupId) {
        if (sessions == null) {
            return;
        }
        for (Map.Entry<String, Entry> e : Map.copyOf(sessions).entrySet()) {
            if (groupId == null || groupId.equals(e.getValue().groupId())) {
                removeEntry(e.getKey(), e.getValue());
                closeQuietly(e.getValue().session());
            }
        }
    }

    private void dispatch(Map<String, Entry> sessions, String json) {
        if (sessions == null || sessions.isEmpty()) {
            return;
        }
        // 보내기 직전에 자격을 다시 본다. disconnect* 는 이 서버의 연결만 끊으므로, 다른 서버에서 처리한
        // 탈퇴·정지·비밀번호 재설정은 여기서 걸러야 한다(docs/decisions/spring-two-instances.md §3 4번).
        Map<String, Entry> targets = Map.copyOf(sessions);
        Set<GroupSocketAccess.Connection> allowed;
        try {
            allowed = access.allowed(targets.values().stream()
                    .map(e -> new GroupSocketAccess.Connection(e.groupId(), e.memberId(), e.tokenIssuedAt()))
                    .collect(Collectors.toSet()));
        } catch (RuntimeException e) {
            // 확인하지 못하면 보내지 않는다. 끊지는 않는다 — 저장이 원천이라 다음 전송이나 재연결 때 채워진다.
            log.warn("그룹 WebSocket 자격 확인 실패 — 이번 전송을 건너뛴다", e);
            return;
        }
        TextMessage message = new TextMessage(json);
        // 세션별 전용 스레드로 넘기고 이 호출은 바로 리턴한다 — 발행자 스레드가 느린
        // 세션 하나 때문에 묶이지 않는 게 이 메서드의 핵심 계약이다.
        for (Map.Entry<String, Entry> e : targets.entrySet()) {
            String sessionId = e.getKey();
            Entry entry = e.getValue();
            if (!allowed.contains(new GroupSocketAccess.Connection(
                    entry.groupId(), entry.memberId(), entry.tokenIssuedAt()))) {
                removeEntry(sessionId, entry);
                closeQuietly(entry.session());
                continue;
            }
            try {
                entry.executor().execute(() -> send(sessionId, entry, message));
            } catch (java.util.concurrent.RejectedExecutionException ex) {
                // 두 경우가 같은 예외로 온다 — ①deregister()가 이미 shutdownNow()를 부른 직후의
                // 경합(이미 정리된 세션, removeEntry가 안전하게 no-op) ②대기 자리가 없어(§클래스
                // javadoc) 이번 전송을 못 받은 느린 세션(뒤처짐 신호, 지금 정리해야 하는 세션).
                // 어느 쪽이든 이 세션에 이 메시지는 못 갔으니 정리하는 게 맞다 — send()가
                // IOException일 때 하는 것과 같은 정리(레지스트리 제거 + 연결 종료).
                removeEntry(sessionId, entry);
                closeQuietly(entry.session());
            }
        }
    }

    private void send(String sessionId, Entry entry, TextMessage message) {
        ConcurrentWebSocketSessionDecorator session = entry.session();
        if (!session.isOpen()) {
            removeEntry(sessionId, entry);
            return;
        }
        try {
            session.sendMessage(message);
        } catch (IOException e) {
            // 실제 끊김(피어 종료)과 데코레이터의 상한 초과(SessionLimitExceededException,
            // IOException의 하위 타입)를 굳이 구분하지 않는다 — 둘 다 "이 세션은 더 이상
            // 정상 전달을 기대할 수 없다"는 결론은 같다.
            log.warn("그룹 WebSocket 전송 실패, 세션을 정리한다 (groupId={}, memberId={})",
                    entry.groupId(), entry.memberId(), e);
            removeEntry(sessionId, entry);
            closeQuietly(session);
        }
    }

    // 두 인덱스에서 같이 뺀다 — 한쪽에만 남으면 닫힌 세션으로 계속 보내려 든다.
    private void removeEntry(String sessionId, Entry entry) {
        removeFrom(sessionsByGroup, entry.groupId(), sessionId, entry);
        removeFrom(sessionsByMember, entry.memberId(), sessionId, entry);
        // executor 자기 자신 위에서 실행 중인 작업이 shutdownNow()를 부르는 것이라 현재
        // 작업을 인터럽트하지는 않는다 — 다음 작업부터 거부되고, 스레드는 곧 종료된다.
        entry.executor().shutdown();
    }

    // 넣기와 «비었으면 떼기» 를 같은 키의 compute 안에서 한다 — 밖에서 하면 마지막 세션이 빠지는 순간 들어온
    // 새 세션이 떼어 낸 맵에 들어가, 연결은 살아 있는데 아무것도 못 받는다.
    private static void addTo(Map<Long, Map<String, Entry>> index, Long key, String sessionId, Entry entry) {
        index.compute(key, (id, sessions) -> {
            Map<String, Entry> target = sessions == null ? new ConcurrentHashMap<>() : sessions;
            target.put(sessionId, entry);
            return target;
        });
    }

    private static void removeFrom(Map<Long, Map<String, Entry>> index, Long key, String sessionId, Entry entry) {
        index.computeIfPresent(key, (id, sessions) -> {
            sessions.remove(sessionId, entry);
            return sessions.isEmpty() ? null : sessions;
        });
    }

    private void closeQuietly(WebSocketSession session) {
        try {
            session.close(CloseStatus.SERVER_ERROR);
        } catch (IOException ignored) {
            // 이미 끊긴 세션 정리 중 실패는 무시한다 — 목적은 레지스트리 정리이지 이 close 자체가 아니다.
        }
    }
}
