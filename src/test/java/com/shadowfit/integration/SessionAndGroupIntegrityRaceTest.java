package com.shadowfit.integration;

import com.shadowfit.dto.group.CreateGroupRequestDto;
import com.shadowfit.dto.login.LoginRequestDto;
import com.shadowfit.dto.login.ReissueRequestDto;
import com.shadowfit.global.security.ws.JwtHandshakeInterceptor;
import com.shadowfit.service.exercise.callback.PoseFrame;
import com.shadowfit.grpc.StopRequest;
import com.shadowfit.grpc.StopResponse;
import com.shadowfit.model.exercise.*;
import com.shadowfit.model.group.*;
import com.shadowfit.model.member.*;
import com.shadowfit.repository.exercise.*;
import com.shadowfit.repository.group.*;
import com.shadowfit.repository.member.*;
import com.shadowfit.service.exercise.*;
import com.shadowfit.service.group.*;
import com.shadowfit.service.member.*;
import com.shadowfit.service.socket.GroupSocketRegistry;
import com.shadowfit.support.MySqlContainerSupport;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;

/**
 * 커밋·잠금·프록시가 실제로 돌아야만 드러나는 버그의 회귀 테스트 — 실제 MySQL, 클래스 단위 {@code @Transactional} 없음.
 *
 * <p>클래스에 {@code @Transactional} 을 붙이면 안 된다. 서비스가 테스트 트랜잭션에 합류해 «예외로 롤백된 삭제» 가
 * 같은 트랜잭션에서는 지워진 것처럼 보인다 — 재사용 탐지가 세션을 안 끊던 버그가 그래서 통과하고 있었다.
 */
@SpringBootTest(properties = {"scheduling.enabled=false", "ai.channel-pool-size=1"})
@ActiveProfiles("race")
class SessionAndGroupIntegrityRaceTest extends MySqlContainerSupport {

    static HttpServer fakeAi;

    @DynamicPropertySource
    static void ai(DynamicPropertyRegistry r) throws Exception {
        fakeAi = HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        fakeAi.createContext("/internal/analysis/stop", exchange -> {
            StopRequest q = StopRequest.parseFrom(exchange.getRequestBody().readAllBytes());
            byte[] body = StopResponse.newBuilder().setSuccess(false).setSessionId(q.getSessionId())
                    .setMessage("진행 중인 세션을 찾을 수 없습니다.").build().toByteArray();
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        fakeAi.start();
        r.add("ai.base-url", () -> "http://127.0.0.1:" + fakeAi.getAddress().getPort());
    }

    @AfterAll static void down() { fakeAi.stop(0); }

    @Autowired MemberService memberService;
    @Autowired com.shadowfit.service.member.ErasureReplayService erasureReplay;
    @Autowired MemberRepository memberRepository;
    @Autowired RefreshTokenRepository refreshTokenRepository;
    @Autowired PasswordEncoder encoder;
    @Autowired GroupService groupService;
    @Autowired GroupEventService groupEventService;
    @Autowired GroupSocketHandler handler;
    @Autowired GroupSocketRegistry registry;
    @Autowired GroupWithdrawalService withdrawal;
    @Autowired GroupRepository groupRepository;
    @Autowired SessionRepository sessions;
    @Autowired ExercisesRepository exercises;
    @Autowired AnalysisStopService analysisStop;
    @Autowired SessionService sessionService;
    @Autowired PoseDataService poseDataService;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager tm;
    @MockitoSpyBean InviteCodeGenerator codes;

    static final AtomicInteger N = new AtomicInteger();

    Member member() {
        String u = "bh" + N.incrementAndGet() + "x" + System.nanoTime() % 1_000_000;
        return memberRepository.saveAndFlush(Member.builder().email(u + "@test.com").username(u)
                .password(encoder.encode("password123")).selectedPersona(SelectedPersona.BEGINNER)
                .workoutLevel(WorkoutLevel.INTERMEDIATE).role(UserRole.USER).build());
    }
    Long group(Member owner, Member... others) {
        Long id = groupService.createGroup(owner.getId(), new CreateGroupRequestDto("모임")).getId();
        for (Member m : others) join(id, m);
        return id;
    }
    void join(Long groupId, Member m) {
        new TransactionTemplate(tm).executeWithoutResult(s -> groupService.admit(
                groupRepository.findByIdForUpdate(groupId).orElseThrow(), memberRepository.findById(m.getId()).orElseThrow()));
    }
    Exercise squat() {
        return exercises.findAll().stream().filter(e -> "SQUAT".equals(e.getCode())).findFirst().orElseThrow();
    }
    Session session(Member m, LocalDateTime start, Status st, BigDecimal avg) {
        return sessions.saveAndFlush(Session.builder().member(m).exercise(squat()).startTime(start)
                .endTime(st == Status.COMPLETED ? start.plusMinutes(10) : null).status(st).totalReps(avg == null ? 0 : 10)
                .avgSyncRate(avg).maxSyncRate(avg).minSyncRate(avg).build());
    }
    PoseFrame rep(int n, double t) {
        return PoseFrame.builder().repNumber(n).timestampSec(t).syncRate(85)
                .jointCoordinates("[]").smoothedKneeAngle(80).build();
    }
    WebSocketSession socket(Long groupId, Member m) {
        WebSocketSession ws = Mockito.mock(WebSocketSession.class);
        Mockito.when(ws.getId()).thenReturn("ws-" + N.incrementAndGet());
        Mockito.when(ws.isOpen()).thenReturn(true);
        Mockito.when(ws.getAttributes()).thenReturn(new HashMap<>(Map.of(
                JwtHandshakeInterceptor.ATTR_GROUP_ID, groupId, JwtHandshakeInterceptor.ATTR_MEMBER_ID, m.getId())));
        return ws;
    }
    @Test
    @DisplayName("폐기된 refresh 가 다시 오면 세션 행이 실제로 지워진다(커밋까지)")
    void 재사용탐지는_세션을_끊어야한다() {
        Member m = member();
        String first = memberService.login(new LoginRequestDto(m.getEmail(), "password123")).getRefreshToken();
        String second = memberService.reissue(new ReissueRequestDto(first)).getRefreshToken();
        String third = memberService.reissue(new ReissueRequestDto(second)).getRefreshToken();
        assertThatThrownBy(() -> memberService.reissue(new ReissueRequestDto(first))).hasMessageContaining("다시 로그인");
        assertThat(refreshTokenRepository.findById(m.getId())).as("refresh 행이 지워져야 한다").isEmpty();
    }

    @Test
    @DisplayName("초대 코드를 재발급하는 순간 글이 올라와도 글 번호가 되돌아가지 않는다 — 되돌아가면 모임이 영영 막힌다")
    void 초대코드_재발급이_글번호를_되돌리지_않는다() throws Exception {
        Member owner = member(), late = member();
        Long g = group(owner);
        AtomicReference<CompletableFuture<Void>> concurrent = new AtomicReference<>();
        Mockito.doAnswer(inv -> {
            // 재발급이 모임을 읽은 뒤, 저장하기 전에 다른 요청이 글을 올린다. 잠금이 있으면 이 글은 재발급이 끝나길 기다리므로
            // 끝까지 기다리지 않는다 — 잠금이 없으면 2초 안에 커밋돼 번호 되돌림이 재현된다.
            CompletableFuture<Void> f = CompletableFuture.runAsync(() -> groupEventService.publish(g, owner.getId(), "B", "{}"));
            concurrent.set(f);
            try { f.get(2, TimeUnit.SECONDS); } catch (TimeoutException waiting) { /* 잠금을 기다리는 중 */ }
            return inv.callRealMethod();
        }).when(codes).generate();
        try { groupService.regenerateInviteCode(g, owner.getId()); } finally { Mockito.reset(codes); }
        concurrent.get().get(20, TimeUnit.SECONDS);

        assertThatCode(() -> groupEventService.publish(g, owner.getId(), "C", "{}")).doesNotThrowAnyException();
        assertThatCode(() -> join(g, late)).as("새 회원 참여도 글을 하나 남긴다").doesNotThrowAnyException();
        assertThat(jdbc.queryForList("SELECT seq FROM group_events WHERE group_id=? ORDER BY seq", Long.class, g))
                .containsExactly(1L, 2L, 3L);
    }

    @Test
    @DisplayName("회원은 소켓으로 서버가 만드는 글을 흉내낼 수 없다")
    void 소켓으로_남의_사진을_가리키는_글을_못만들어야한다() throws Exception {
        Member victim = member(), attacker = member();
        Long g = group(victim, attacker);
        groupEventService.publish(g, victim.getId(), GroupEventTypes.SESSION_SHARED, "{\"photoUrl\":\"/feed-photos/victim.jpg\"}");
        handler.handleMessage(socket(g, attacker), new TextMessage(
                "{\"type\":\"SESSION_SHARED\",\"payload\":{\"memo\":\"위조\",\"photoUrl\":\"/feed-photos/victim.jpg\"}}"));
        Integer forged = jdbc.queryForObject("SELECT COUNT(*) FROM group_events WHERE group_id=? AND sender_id=? AND event_type='SESSION_SHARED'",
                Integer.class, g, attacker.getId());
        List<String> toDelete = new TransactionTemplate(tm).execute(s -> { var r = withdrawal.detachMember(attacker.getId()); s.setRollbackOnly(); return r; });
        assertThat(forged).as("위조 공유 글 수; 공격자 탈퇴 때 지울 사진=" + toDelete).isZero();
    }

    @Test
    @DisplayName("허용된 타입으로도 소켓에서 photoUrl 을 못 싣는다 — 탈퇴 때 남의 사진이 지워진다")
    void 허용된_타입에도_사진주소는_저장되지_않는다() throws Exception {
        Member victim = member(), attacker = member();
        Long g = group(victim, attacker);
        handler.handleMessage(socket(g, attacker), new TextMessage(
                "{\"type\":\"REP_COMPLETED\",\"payload\":{\"rep\":1,\"photoUrl\":\"/feed-photos/victim.jpg\"}}"));
        List<String> toDelete = new TransactionTemplate(tm).execute(s -> { var r = withdrawal.detachMember(attacker.getId()); s.setRollbackOnly(); return r; });
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM group_events WHERE group_id=? AND sender_id=?", Integer.class, g, attacker.getId())).isOne();
        assertThat(toDelete).isEmpty();
    }

    @Test
    @DisplayName("모임을 나가면 그 모임 소켓만 끊긴다 — 다른 모임 연결은 산다")
    void 나간_사람은_실시간_글을_못받아야한다() throws Exception {
        Member owner = member(), left = member();
        Long g = group(owner, left);
        WebSocketSession ws = socket(g, left);
        registry.register(g, left.getId(), null, ws);
        Long other = group(left);
        WebSocketSession otherWs = socket(other, left);
        registry.register(other, left.getId(), null, otherWs);
        groupService.leaveGroup(g, left.getId());
        groupEventService.publish(g, owner.getId(), GroupEventTypes.SESSION_SHARED, "{\"memo\":\"나간 뒤 글\"}");
        Mockito.verify(ws, Mockito.after(1500).never()).sendMessage(any());
        Mockito.verify(ws).close(any());
        Mockito.verify(otherWs, Mockito.never()).close(any());
    }

    @Test
    @DisplayName("종료를 눌렀는데 AI 가 세션을 모르면 저장된 회차로 완료한다")
    void AI가_세션을_잃어도_저장된_회차로_완료돼야한다() {
        Member m = member();
        Session s = session(m, LocalDateTime.now().minusMinutes(5), Status.IN_PROGRESS, null);
        poseDataService.savePoseDataBatch(s.getId(), List.of(rep(1, 10), rep(1, 11)));
        poseDataService.savePoseDataBatch(s.getId(), List.of(rep(2, 14), rep(2, 15)));
        sessionService.endSession(s.getId(), m.getId());
        analysisStop.stop(s.getId(), false);
        assertThat(sessions.findById(s.getId()).orElseThrow().getStatus()).as("회차 2개가 DB 에 있다").isEqualTo(Status.COMPLETED);
    }

    @Test
    @DisplayName("복원으로 되살아난 그룹장 — 실제 커밋에서 모임을 넘기고 지워진다(created_by CASCADE 로 모임이 사라지지 않는다)")
    void resurrectedOwner_handsOver_andIsErased() {
        Member owner = member(), heir = member();
        Long groupId = groupService.createGroup(owner.getId(), new com.shadowfit.dto.group.CreateGroupRequestDto("복원")).getId();
        new TransactionTemplate(tm).executeWithoutResult(s ->
                groupService.admit(groupRepository.findById(groupId).orElseThrow(), memberRepository.findById(heir.getId()).orElseThrow()));
        jdbc.update("INSERT INTO member_erasures (member_id, member_created_at, erased_at) SELECT id, created_at, NOW(6) FROM users WHERE id = ?",
                owner.getId());

        assertThat(erasureReplay.replay()).isEqualTo(1);

        assertThat(memberRepository.findById(owner.getId())).isEmpty();
        assertThat(jdbc.queryForObject("SELECT created_by FROM workout_groups WHERE id = ?", Long.class, groupId)).isEqualTo(heir.getId());
        assertThat(jdbc.queryForList("SELECT CONCAT(member_id, ':', role, ':', status) FROM group_members WHERE group_id = ?", String.class, groupId))
                .containsExactly(heir.getId() + ":OWNER:ACTIVE");
    }
}
