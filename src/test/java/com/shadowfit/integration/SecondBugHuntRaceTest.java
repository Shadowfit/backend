package com.shadowfit.integration;

import com.shadowfit.controller.MemberController;
import com.shadowfit.dto.group.CreateGroupRequestDto;
import com.shadowfit.dto.login.*;
import com.shadowfit.dto.moderation.ReportRequestDto;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.global.security.auth.CustomUserDetails;
import com.shadowfit.model.exercise.*;
import com.shadowfit.model.group.*;
import com.shadowfit.model.member.*;
import com.shadowfit.model.moderation.*;
import com.shadowfit.repository.exercise.*;
import com.shadowfit.repository.group.*;
import com.shadowfit.repository.member.*;
import com.shadowfit.service.exercise.AnalysisRequestSender;
import com.shadowfit.service.exercise.AnalysisStartCommand;
import com.shadowfit.service.exercise.SessionTargets;
import com.shadowfit.service.group.*;
import com.shadowfit.service.member.*;
import com.shadowfit.service.moderation.*;
import com.shadowfit.support.MySqlContainerSupport;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;

/**
 * 전체 코드 점검 2차(2026-12-25)에서 재현한 버그의 회귀 테스트. 커밋·프록시·콜레이션·동시 요청이 있어야 드러나는 것들이라
 * 실제 MySQL 을 쓰고 클래스 단위 {@code @Transactional} 을 두지 않는다(이유는 {@link SessionAndGroupIntegrityRaceTest}).
 */
@SpringBootTest(properties = {"scheduling.enabled=false", "spring.grpc.server.enabled=false"})
@ActiveProfiles("race")
class SecondBugHuntRaceTest extends MySqlContainerSupport {

    @Autowired MemberService memberService;
    @Autowired MemberController memberController;
    @Autowired MemberRepository members;
    @Autowired PasswordResetService passwordResetService;
    @Autowired PasswordResetCodeRepository codes;
    @Autowired PasswordEncoder encoder;
    @Autowired ErasureReplayService erasureReplayService;
    @Autowired GroupService groupService;
    @Autowired GroupEventService groupEventService;
    @Autowired GroupRepository groups;
    @Autowired GroupEventRepository events;
    @Autowired EventCheerRepository cheers;
    @Autowired GroupFeedService feed;
    @Autowired ContentReportService reports;
    @Autowired AdminModerationService moderation;
    @Autowired SessionRepository sessions;
    @Autowired ExercisesRepository exercises;
    @Autowired AnalysisRequestSender analysisRequestSender;
    @Autowired CircuitBreakerRegistry breakers;
    @Autowired com.shadowfit.repository.outbox.OutboxEventRepository outbox;
    @Autowired com.shadowfit.service.member.MemberPurgeService purge;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager tm;

    static final AtomicInteger N = new AtomicInteger();
    static final String PW = "password123";

    Member member(String prefix) {
        String u = prefix + N.incrementAndGet() + "x" + System.nanoTime() % 1_000_000;
        return members.saveAndFlush(Member.builder().email(u + "@test.com").username(u)
                .password(encoder.encode(PW)).selectedPersona(SelectedPersona.BEGINNER)
                .workoutLevel(WorkoutLevel.INTERMEDIATE).role(UserRole.USER).build());
    }

    Long group(Member owner, Member... others) {
        Long id = groupService.createGroup(owner.getId(), new CreateGroupRequestDto("모임")).getId();
        for (Member m : others) {
            new TransactionTemplate(tm).executeWithoutResult(s -> groupService.admit(
                    groups.findByIdForUpdate(id).orElseThrow(), members.findById(m.getId()).orElseThrow()));
        }
        return id;
    }

    GroupEvent post(Long groupId, Member who, String payload) {
        return groupEventService.publish(groupId, who.getId(), GroupEventTypes.SESSION_SHARED, payload);
    }

    // ── 계정 ──

    @Test
    void 악센트만_다른_이메일로는_로그인되지_않는다() {
        Member m = member("kim");
        String variant = m.getEmail().replaceFirst("kim", "kím");
        assertThat(members.findByEmail(variant)).as("전제: 운영 콜레이션은 악센트를 무시해 같은 회원을 찾는다").isPresent();

        // 통과하면 한도는 변형마다 따로 세는데 계정은 하나라, 변형을 바꿔 가며 한도 없이 찍을 수 있다.
        assertThatThrownBy(() -> memberService.login(new LoginRequestDto(variant, PW)))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.LOGIN_INPUT_INVALID));
        assertThat(memberService.login(new LoginRequestDto(m.getEmail().toUpperCase(Locale.ROOT), PW))).isNotNull();
    }

    @Test
    void 악센트만_다른_이메일로는_비밀번호를_재설정할_수_없다() {
        Member m = member("kim");
        codes.saveAndFlush(new PasswordResetCode(m.getId(), encoder.encode("123456"), LocalDateTime.now().plusMinutes(5), 0));
        String variant = m.getEmail().replaceFirst("kim", "kím");
        assertThatThrownBy(() -> passwordResetService.confirm(new PasswordResetConfirmDto(variant, "123456", "new-password456")))
                .isInstanceOf(BusinessException.class);
        assertThat(codes.findById(m.getId()).orElseThrow().getAttempts()).as("남의 시도 횟수도 쓰지 않는다").isZero();
    }

    @Test
    void 가입_때와_대소문자가_다른_이메일로도_내_온보딩과_탈퇴가_된다() {
        Member m = member("Kim");
        CustomUserDetails me = new CustomUserDetails(m);
        String typed = m.getEmail().toLowerCase(Locale.ROOT);
        assertThat(memberController.getOnboarding(typed, me).getStatusCode().value()).isEqualTo(200);
        assertThat(memberController.deleteMember(typed, me).getStatusCode().value()).isEqualTo(204);
        assertThat(members.findById(m.getId())).isEmpty();
    }

    @Test
    void 재설정_전에_받은_refresh_로_새_세션을_끊을_수_없다() throws Exception {
        Member m = member("rt");
        String old = memberService.login(new LoginRequestDto(m.getEmail(), PW)).getRefreshToken();
        Thread.sleep(1100); // 토큰 발급 시각이 초 단위다
        codes.saveAndFlush(new PasswordResetCode(m.getId(), encoder.encode("123456"), LocalDateTime.now().plusMinutes(5), 0));
        passwordResetService.confirm(new PasswordResetConfirmDto(m.getEmail(), "123456", "new-password456"));
        String fresh = memberService.login(new LoginRequestDto(m.getEmail(), "new-password456")).getRefreshToken();

        assertThatThrownBy(() -> memberService.reissue(new ReissueRequestDto(old))).isInstanceOf(BusinessException.class);
        assertThatCode(() -> memberService.reissue(new ReissueRequestDto(fresh))).doesNotThrowAnyException();
    }

    @Test
    void 아직_못_지운_탈퇴_회원의_파기_기록은_기간이_지나도_남는다() {
        Member m = member("er");
        jdbc.update("INSERT INTO member_erasures (member_id, member_created_at, erased_at) SELECT id, created_at, ? FROM users WHERE id=?",
                LocalDateTime.now().minusDays(41), m.getId());
        erasureReplayService.purgeOldRecords();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM member_erasures WHERE member_id=?", Integer.class, m.getId())).isEqualTo(1);
        jdbc.update("DELETE FROM member_erasures WHERE member_id=?", m.getId());
    }

    // ── 모임 ──

    @Test
    void 혼자_남은_그룹장이_나가면_피드_사진도_지운다() {
        Member owner = member("ow");
        Long g = group(owner);
        String photo = UUID.randomUUID() + ".jpg";
        post(g, owner, "{\"photoUrl\":\"/feed-photos/" + photo + "\"}");
        groupService.leaveGroup(g, owner.getId());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE payload LIKE ?", Integer.class, "%" + photo + "%"))
                .as("사진 삭제 이벤트").isEqualTo(1);
    }

    @Test
    void 탈퇴하면_가입_알림_글에도_닉네임이_남지_않는다() {
        Member owner = member("ow"), gone = member("gone"), stays = member("stay");
        Long g = group(owner, gone, stays);
        memberService.deleteAccount(gone.getEmail());
        assertThat(events.findPayloadsByGroupId(g)).noneMatch(p -> p.contains(gone.getUsername()))
                .anyMatch(p -> p.contains(stays.getUsername()));
    }

    /** V50 은 빈 DB 에 이미 한 번 적용돼 있다. 지우기만 하는 문장이라, 예전 탈퇴 흔적을 만들어 놓고 같은 파일을 다시 돌려 본다. */
    @Test
    void V50_은_탈퇴한_회원의_가입_알림만_지우고_깨진_행에도_멈추지_않는다() throws Exception {
        Member owner = member("ow"), gone = member("gone"), stays = member("stay");
        Long g = group(owner, gone, stays);
        post(g, stays, "{\"memberId\":" + gone.getId() + ",\"caption\":\"다른 종류\"}");
        List<String> unknown = List.of("깨진 내용", "{}", "[1]", "{\"memberId\":null}", "{\"memberId\":\"" + gone.getId() + "\"}");
        unknown.forEach(p -> groupEventService.publish(g, null, GroupEventTypes.MEMBER_JOINED, p));
        jdbc.update("DELETE FROM users WHERE id = ?", gone.getId());   // 예전 탈퇴 — 가입 알림이 남는다
        List<String> before = events.findPayloadsByGroupId(g);
        assertThat(before).anyMatch(p -> p.contains(gone.getUsername()));

        rerun("V50__delete_join_notices_of_withdrawn_members.sql");

        assertThat(events.findPayloadsByGroupId(g)).containsExactlyInAnyOrderElementsOf(
                before.stream().filter(p -> !p.contains(gone.getUsername())).toList());
        assertThat(events.findPayloadsByGroupId(g)).hasSize(before.size() - 1).containsAll(unknown)
                .anyMatch(p -> p.contains(stays.getUsername()));
    }

    @Test
    void V51_은_탈퇴한_회원의_운동_글만_지우고_사진_삭제를_맡긴다() throws Exception {
        Member owner = member("ow"), gone = member("gone"), stays = member("stay");
        Long g = group(owner, gone, stays);
        String lost = UUID.randomUUID() + ".jpg", kept = UUID.randomUUID() + ".jpg";
        String mine = "{\"memberId\":" + gone.getId() + ",\"username\":\"" + gone.getUsername() + "\",\"photoUrl\":";
        post(g, gone, mine + "\"/feed-photos/" + lost + "\"}");
        post(g, gone, mine + "\"/feed-photos/" + kept + "\"}");
        post(g, gone, mine + "null}");
        post(g, gone, "깨진 내용");
        groupEventService.publish(g, gone.getId(), GroupEventTypes.SESSION_COMPLETED, mine + "null}");
        String staysPost = "{\"username\":\"" + stays.getUsername() + "\",\"photoUrl\":\"/feed-photos/" + kept + "\"}";
        post(g, stays, staysPost);
        groupEventService.publish(g, gone.getId(), "CHAT", "{\"text\":\"안녕\"}");
        jdbc.update("DELETE FROM users WHERE id = ?", gone.getId());   // 예전 탈퇴 — 글이 남고 작성자만 비워진다

        rerun("V51__delete_posts_of_withdrawn_members.sql");

        assertThat(events.findPayloadsByGroupId(g)).contains(staysPost, "{\"text\":\"안녕\"}")
                .noneMatch(p -> p.startsWith(mine) || p.equals("깨진 내용"))
                .hasSize(2 + 2);   // 위 둘 + 가입 알림 둘(V50 이 맡는다)
        List<Long> purges = jdbc.queryForList("SELECT id FROM outbox_events WHERE event_type = 'PURGE_MEMBER_DATA' "
                + "AND aggregate_id = ?", Long.class, gone.getId());
        assertThat(purges).as("남이 쓰는 사진은 빼고 하나만").hasSize(1);
        var event = outbox.findById(purges.get(0)).orElseThrow();
        assertThat(event.getPayload()).contains(lost);
        assertThat(purge.dispatch(event)).isEqualTo(com.shadowfit.model.outbox.DispatchOutcome.SENT);   // 앱이 읽을 수 있는 모양인가
    }

    void rerun(String migration) throws Exception {
        try (var con = jdbc.getDataSource().getConnection()) {
            org.springframework.jdbc.datasource.init.ScriptUtils.executeSqlScript(con,
                    new org.springframework.core.io.support.EncodedResource(
                            new org.springframework.core.io.ClassPathResource("db/migration/" + migration), "UTF-8"));
        }
    }

    // ── 신고 ──

    @Test
    void 대상이_먼저_지워진_신고도_관리자가_닫을_수_있다() {
        Member a = member("a"), b = member("b");
        Long g = group(a, b);
        GroupEvent e = post(g, a, "{}");
        Long cheerId = feed.cheer(g, e.getSeq(), a.getId(), "화이팅").get(0).id();
        reports.report(b.getId(), new ReportRequestDto(ReportTargetType.CHEER, cheerId, ReportReason.values()[0], null));
        feed.uncheer(g, e.getSeq(), a.getId());

        moderation.restore(ReportTargetType.CHEER, cheerId, "admin@test.com", null);
        assertThat(jdbc.queryForObject("SELECT status FROM content_reports WHERE target_type='CHEER' AND target_id=?", String.class, cheerId))
                .isEqualTo("DISMISSED");
    }

    /** V52 의 두 번째 문장(예전 신고 채우기)만 다시 돌린다 — 첫 문장(열 추가)은 두 번 못 한다. */
    @Test
    void V52_는_남아_있는_응원의_문구를_예전_신고에_옮긴다() throws Exception {
        Member a = member("a"), b = member("b");
        Long g = group(a, b);
        GroupEvent e = post(g, a, "{}");
        Long cheerId = feed.cheer(g, e.getSeq(), a.getId(), "화이팅").get(0).id();
        reports.report(b.getId(), new ReportRequestDto(ReportTargetType.CHEER, cheerId, ReportReason.values()[0], null));
        reports.report(b.getId(), new ReportRequestDto(ReportTargetType.FEED_POST, e.getId(), ReportReason.values()[0], null));
        jdbc.update("UPDATE content_reports SET reported_text = NULL WHERE reporter_id = ?", b.getId());

        String sql = new org.springframework.core.io.ClassPathResource("db/migration/V52__add_reported_text.sql")
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        jdbc.update(sql.substring(sql.indexOf("UPDATE content_reports"), sql.lastIndexOf(';')));

        assertThat(jdbc.queryForList("SELECT CONCAT(target_type, ':', COALESCE(reported_text, '없음')) FROM content_reports "
                + "WHERE reporter_id = ?", String.class, b.getId())).containsExactlyInAnyOrder("CHEER:화이팅", "FEED_POST:없음");
    }

    @Test
    void 숨김이_커밋되기_직전에_지운_응원도_다시_쓰면_숨겨져_있다() throws Exception {
        Member a = member("a"), b = member("b");
        Long g = group(a, b);
        GroupEvent e = post(g, b, "{}");
        Long cheerId = feed.cheer(g, e.getSeq(), a.getId(), "신고될 문구").get(0).id();

        try (java.sql.Connection hide = java.sql.DriverManager.getConnection(
                MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())) {
            hide.setAutoCommit(false);
            hide.createStatement().executeUpdate("UPDATE event_cheers SET moderation_status = 'HIDDEN' WHERE id = " + cheerId);
            var uncheer = java.util.concurrent.CompletableFuture.runAsync(() -> feed.uncheer(g, e.getSeq(), a.getId()));
            Thread.sleep(1000);
            assertThat(uncheer.isDone()).as("지우기가 숨김의 커밋을 기다려야 한다").isFalse();
            hide.commit();
            uncheer.get(20, java.util.concurrent.TimeUnit.SECONDS);
        }

        assertThat(feed.cheer(g, e.getSeq(), a.getId(), "다시 쓴 문구")).isEmpty();
        assertThat(jdbc.queryForMap("SELECT id, moderation_status, withdrawn FROM event_cheers WHERE member_id = ?", a.getId()))
                .containsEntry("id", cheerId).containsEntry("moderation_status", "HIDDEN").containsEntry("withdrawn", false);
    }

    @Test
    void 지우기가_커밋되기_직전에_다시_쓴_응원은_보인다() throws Exception {
        Member a = member("a"), b = member("b");
        Long g = group(a, b);
        GroupEvent e = post(g, b, "{}");
        Long cheerId = feed.cheer(g, e.getSeq(), a.getId(), "처음 문구").get(0).id();

        whileUncommitted("UPDATE event_cheers SET withdrawn = TRUE, message = '' WHERE id = " + cheerId,
                () -> feed.cheer(g, e.getSeq(), a.getId(), "다시 쓴 문구"));

        assertThat(jdbc.queryForMap("SELECT message, withdrawn FROM event_cheers WHERE id = ?", cheerId))
                .containsEntry("message", "다시 쓴 문구").containsEntry("withdrawn", false);
    }

    @Test
    void 자동_숨김이_커밋되기_직전에_복구해도_숨김이_풀린다() throws Exception {
        Member a = member("a"), b = member("b");
        Long g = group(a, b);
        GroupEvent e = post(g, b, "{}");
        Long cheerId = feed.cheer(g, e.getSeq(), a.getId(), "문구").get(0).id();

        whileUncommitted("UPDATE event_cheers SET moderation_status = 'HIDDEN' WHERE id = " + cheerId,
                () -> moderation.restore(ReportTargetType.CHEER, cheerId, "admin@test.local", null));
        whileUncommitted("UPDATE group_events SET moderation_status = 'HIDDEN' WHERE id = " + e.getId(),
                () -> moderation.restore(ReportTargetType.FEED_POST, e.getId(), "admin@test.local", null));

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM event_cheers WHERE id = ? AND moderation_status IS NULL",
                Integer.class, cheerId)).as("응원").isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM group_events WHERE id = ? AND moderation_status IS NULL",
                Integer.class, e.getId())).as("글").isEqualTo(1);
    }

    @Test
    void 첫_신고가_커밋되기_직전에_지우고_다시_써도_신고가_이어진다() throws Exception {
        Member a = member("a"), b = member("b");
        Long g = group(a, b);
        GroupEvent e = post(g, b, "{}");
        Long cheerId = feed.cheer(g, e.getSeq(), a.getId(), "신고될 문구").get(0).id();

        var uncheer = new org.springframework.transaction.support.TransactionTemplate(tm).execute(tx -> {
            reports.report(b.getId(), new ReportRequestDto(ReportTargetType.CHEER, cheerId, ReportReason.values()[0], null));
            var f = java.util.concurrent.CompletableFuture.runAsync(() -> feed.uncheer(g, e.getSeq(), a.getId()));
            try { Thread.sleep(1000); } catch (InterruptedException x) { throw new IllegalStateException(x); }
            return f;
        });
        uncheer.get(20, java.util.concurrent.TimeUnit.SECONDS);
        feed.cheer(g, e.getSeq(), a.getId(), "다시 쓴 문구");

        assertThat(jdbc.queryForList("SELECT id FROM event_cheers WHERE member_id = ?", Long.class, a.getId()))
                .as("신고가 가리키는 행이 그대로여야 한다").containsExactly(cheerId);
    }

    /** 다른 트랜잭션이 sql 을 실행하고 아직 커밋하지 않은 사이에 action 을 시작시키고, 1초 뒤 커밋한다. */
    private void whileUncommitted(String sql, Runnable action) throws Exception {
        try (java.sql.Connection other = java.sql.DriverManager.getConnection(
                MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())) {
            other.setAutoCommit(false);
            other.createStatement().executeUpdate(sql);
            var running = java.util.concurrent.CompletableFuture.runAsync(action);
            Thread.sleep(1000);
            other.commit();
            running.get(20, java.util.concurrent.TimeUnit.SECONDS);
        }
    }

    @Test
    void 두번째와_세번째_신고가_동시에_와도_숨긴다() throws Exception {
        Member author = member("au"), r1 = member("r"), r2 = member("r"), r3 = member("r");
        Long g = group(author, r1, r2, r3);
        int visible = 0;
        for (int i = 0; i < 10; i++) {
            Long id = post(g, author, "{}").getId();
            ReportRequestDto req = new ReportRequestDto(ReportTargetType.FEED_POST, id, ReportReason.values()[0], null);
            reports.report(r1.getId(), req);
            CyclicBarrier b = new CyclicBarrier(2);
            List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());
            List<Thread> ts = new ArrayList<>();
            for (Member r : List.of(r2, r3)) {
                Thread t = new Thread(() -> { try { b.await(); reports.report(r.getId(), req); } catch (Throwable x) { errors.add(x); } });
                t.start(); ts.add(t);
            }
            for (Thread t : ts) t.join();
            assertThat(errors).isEmpty();
            if (events.findById(id).orElseThrow().getModerationStatus() != ModerationStatus.HIDDEN) visible++;
        }
        assertThat(visible).as("3명이 신고했는데 안 숨겨진 글(10개 중)").isZero();
    }

    @Test
    void 응원을_고치는_사이_숨겨도_숨김이_풀리지_않는다() {
        Member a = member("a");
        Long g = group(a);
        GroupEvent e = post(g, a, "{}");
        Long id = feed.cheer(g, e.getSeq(), a.getId(), "하나").get(0).id();
        TransactionTemplate outer = new TransactionTemplate(tm);
        TransactionTemplate other = new TransactionTemplate(tm);
        other.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        outer.executeWithoutResult(s -> {
            EventCheer c = cheers.findById(id).orElseThrow();
            other.executeWithoutResult(x -> cheers.hideIfVisible(id));
            c.changeMessage("둘");
        });
        assertThat(cheers.findById(id).orElseThrow()).satisfies(c -> {
            assertThat(c.getMessage()).isEqualTo("둘");
            assertThat(c.getModerationStatus()).isEqualTo(ModerationStatus.HIDDEN);
        });
    }

    // ── 운동 시작 ──

    @Test
    void 서킷이_열려_있을_때_시작한_세션은_바로_FAILED_가_된다() throws Exception {
        Exercise squat = exercises.findAll().stream().filter(x -> "SQUAT".equals(x.getCode())).findFirst().orElseThrow();
        List<CircuitBreaker> all = breakers.getAllCircuitBreakers().stream().filter(c -> c.getName().startsWith("aiServer-")).toList();
        assertThat(all).isNotEmpty();
        all.forEach(CircuitBreaker::transitionToForcedOpenState);
        try {
            Session s = sessions.saveAndFlush(Session.builder().member(member("cb")).exercise(squat)
                    .startTime(LocalDateTime.now()).status(Status.IN_PROGRESS).totalReps(0).build());
            analysisRequestSender.send(new AnalysisStartCommand(s.getId(), squat.getId(),
                    "", "BEGINNER", "n", "FULL", new SessionTargets("SQUAT", 10, 0, 80, 60), null));
            Session after = null;
            for (int i = 0; i < 50; i++) { // @Async — 최대 5초
                after = sessions.findById(s.getId()).orElseThrow();
                if (after.getStatus() != Status.IN_PROGRESS) break;
                Thread.sleep(100);
            }
            assertThat(after.getStatus()).isEqualTo(Status.FAILED);
            assertThat(after.getEndTime()).isNotNull();
        } finally {
            all.forEach(CircuitBreaker::reset);
        }
    }
}
