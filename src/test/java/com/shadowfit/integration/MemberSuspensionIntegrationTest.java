package com.shadowfit.integration;

import com.jayway.jsonpath.JsonPath;
import com.shadowfit.model.group.Group;
import com.shadowfit.model.group.GroupMember;
import com.shadowfit.model.group.GroupMemberStatus;
import com.shadowfit.model.group.GroupRole;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.model.moderation.ModerationAction;
import com.shadowfit.model.moderation.ModerationActionType;
import com.shadowfit.model.moderation.ReportStatus;
import com.shadowfit.repository.group.EventCheerRepository;
import com.shadowfit.repository.group.GroupEventRepository;
import com.shadowfit.repository.group.GroupMemberRepository;
import com.shadowfit.repository.group.GroupRepository;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.repository.member.RefreshTokenRepository;
import com.shadowfit.repository.moderation.ContentReportRepository;
import com.shadowfit.repository.moderation.ModerationActionRepository;
import com.shadowfit.service.group.GroupEventService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 회원 정지·해제 (문서 40 R4) — HTTP 로 통째로. 지키는 것:
 * ① 이미 받은 access 로도 다음 요청부터 403(A009), 재발급·로그인도 같은 코드, 틀린 비밀번호에는 정지 사실을 말하지 않는다
 * ② 해제하면 다시 로그인된다 ③ 기간이 지나면 해제 없이도 풀린다 ④ 글·응원이 안 보였다가 돌아온다
 * ⑤ 관리자(본인 포함) 409, 일반 회원이 부르면 403, 기간을 빠뜨리면 400(영구로 해석하지 않는다)
 * ⑥ 회원 신고가 닫히고 조치마다 기록이 남는다 ⑦ 정지 전에 읽은 회원을 뒤늦게 저장해도 정지가 안 풀린다
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "scheduling.enabled=false",
        "support.email=help@test.com",
        "spring.grpc.server.enabled=false"
})
@DisplayName("회원 정지·해제 통합테스트 (문서 40 R4)")
class MemberSuspensionIntegrationTest {

    private static final AtomicInteger NEXT_IP = new AtomicInteger(1);
    private static final String PASSWORD = "password123";

    @Autowired private MockMvc mockMvc;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private MemberRepository memberRepository;
    @Autowired private RefreshTokenRepository refreshTokenRepository;
    @Autowired private GroupRepository groupRepository;
    @Autowired private GroupMemberRepository groupMemberRepository;
    @Autowired private GroupEventRepository groupEventRepository;
    @Autowired private EventCheerRepository eventCheerRepository;
    @Autowired private ContentReportRepository reportRepository;
    @Autowired private ModerationActionRepository actionRepository;
    @Autowired private GroupEventService groupEventService;

    private Member bad, viewer, admin;
    private String badToken, badRefresh, viewerToken, adminToken;
    private Group group;

    @BeforeEach
    void setUp() throws Exception {
        bad = save("sp-bad", UserRole.USER);
        viewer = save("sp-viewer", UserRole.USER);
        admin = save("sp-admin", UserRole.ADMIN);
        String login = body(login(bad, PASSWORD).andExpect(status().isOk()));
        badToken = JsonPath.read(login, "$.accessToken");
        badRefresh = JsonPath.read(login, "$.refreshToken");
        viewerToken = JsonPath.read(body(login(viewer, PASSWORD)), "$.accessToken");
        adminToken = JsonPath.read(body(login(admin, PASSWORD)), "$.accessToken");

        group = groupRepository.saveAndFlush(Group.builder().name("정지 시험").inviteCode("SUSPEND1").createdBy(viewer).build());
        for (Member m : List.of(bad, viewer)) {
            groupMemberRepository.saveAndFlush(GroupMember.builder()
                    .group(group).member(m).role(GroupRole.MEMBER).status(GroupMemberStatus.ACTIVE).build());
        }
    }

    @AfterEach
    void tearDown() {
        actionRepository.deleteAll();
        reportRepository.deleteAll();
        eventCheerRepository.deleteAll();
        groupEventRepository.deleteAll(groupEventRepository.findAllByGroupIdAndSeqGreaterThanOrderBySeqAsc(group.getId(), 0L));
        groupMemberRepository.findAllByGroupIdAndStatus(group.getId(), GroupMemberStatus.ACTIVE).forEach(groupMemberRepository::delete);
        groupRepository.delete(group);
        refreshTokenRepository.deleteAll();
        memberRepository.deleteAll(memberRepository.findAllById(List.of(bad.getId(), viewer.getId(), admin.getId())));
    }

    @Test
    @DisplayName("①② 정지 직후 API·재발급·로그인이 전부 403(A009)이고, 해제하면 다시 로그인된다")
    void suspendBlocksEverything_unsuspendRestores() throws Exception {
        call(get("/groups/mine"), badToken).andExpect(status().isOk());

        suspend("DAYS_7", "욕설").andExpect(status().isNoContent());

        call(get("/groups/mine"), badToken).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("A009"))
                .andExpect(jsonPath("$.message").value(containsString("까지 이용할 수 없습니다")))
                .andExpect(jsonPath("$.message").value(containsString("help@test.com")));
        reissue(badRefresh).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("A009"));
        login(bad, PASSWORD).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("A009"))
                .andExpect(jsonPath("$.message").value(containsString("help@test.com")));
        // 비밀번호를 모르는 사람에게는 정지 여부를 말하지 않는다
        login(bad, "wrong-password").andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("A005"));
        // 다른 회원은 그대로
        call(get("/groups/mine"), viewerToken).andExpect(status().isOk());

        unsuspend().andExpect(status().isNoContent());
        call(get("/groups/mine"), badToken).andExpect(status().isOk());
        reissue(badRefresh).andExpect(status().isUnauthorized()); // 정지 때 지운 refresh 는 살아나지 않는다
        login(bad, PASSWORD).andExpect(status().isOk());
    }

    @Test
    @DisplayName("③ 기간이 지나면 해제하지 않아도 풀리고, 영구 정지는 문구가 다르다")
    void expiresByItself_permanentHasItsOwnMessage() throws Exception {
        suspend("PERMANENT", null).andExpect(status().isNoContent());
        login(bad, PASSWORD).andExpect(jsonPath("$.message").value(containsString("영구 정지")));

        setUntil(LocalDateTime.now().minusSeconds(1));
        login(bad, PASSWORD).andExpect(status().isOk());
        // 이미 만료됐으면 해제는 할 일이 없다 — 기록도 안 남긴다
        unsuspend().andExpect(status().isNoContent());
        assertThat(actionRepository.findAll()).extracting(ModerationAction::getAction)
                .containsExactly(ModerationActionType.SUSPEND);
    }

    @Test
    @DisplayName("④ 정지 중에는 글·응원이 안 보이고 반응도 404, 해제하면 돌아온다 — 지우지 않는다")
    void contentHiddenWhileSuspended() throws Exception {
        long badSeq = groupEventService.publish(group.getId(), bad.getId(), "SESSION_SHARED", "{\"caption\":\"나쁜 글\"}").getSeq();
        long mySeq = groupEventService.publish(group.getId(), viewer.getId(), "SESSION_SHARED", "{\"caption\":\"내 글\"}").getSeq();
        call(put("/groups/" + group.getId() + "/events/" + mySeq + "/cheers").contentType(MediaType.APPLICATION_JSON)
                .content("{\"message\":\"화이팅\"}"), badToken).andExpect(status().isOk());
        feed().andExpect(jsonPath("$.items", hasSize(2))).andExpect(jsonPath("$.items[0].cheers", hasSize(1)));

        suspend("DAYS_30", null);
        feed().andExpect(jsonPath("$.items", hasSize(1))).andExpect(jsonPath("$.items[0].cheers", hasSize(0)));
        call(get("/groups/" + group.getId() + "/events").param("afterSeq", "0"), viewerToken).andExpect(jsonPath("$", hasSize(1)));
        call(put("/groups/" + group.getId() + "/events/" + badSeq + "/reactions/HEART"), viewerToken).andExpect(status().isNotFound());
        call(get("/friends"), viewerToken).andExpect(jsonPath("$", hasSize(0)));

        unsuspend();
        feed().andExpect(jsonPath("$.items", hasSize(2))).andExpect(jsonPath("$.items[0].cheers", hasSize(1)));
    }

    @Test
    @DisplayName("⑤ 관리자 계정은 409, 일반 회원이 부르면 403, 기간이 없거나 모르는 값이면 400, 없는 회원 404")
    void guards() throws Exception {
        suspend(admin.getId(), "{\"period\":\"DAYS_7\"}", adminToken).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("U011"));
        suspend(bad.getId(), "{\"period\":\"DAYS_7\"}", viewerToken).andExpect(status().isForbidden());
        suspend(bad.getId(), "{}", adminToken).andExpect(status().isBadRequest());
        suspend(bad.getId(), "{\"period\":\"DAYS_1\"}", adminToken).andExpect(status().isBadRequest());
        suspend(999_999L, "{\"period\":\"DAYS_7\"}", adminToken).andExpect(status().isNotFound());
        assertThat(actionRepository.count()).isZero();
        call(get("/groups/mine"), badToken).andExpect(status().isOk());
    }

    @Test
    @DisplayName("⑥ 회원 신고는 닫히고 글 신고는 남는다. 조치마다 기간이 적힌 기록 한 줄, 회원 상세에 정지와 신고 수")
    void closesMemberReports_andRecords() throws Exception {
        groupEventService.publish(group.getId(), bad.getId(), "SESSION_SHARED", "{}");
        Integer postId = JsonPath.read(body(feed()), "$.items[0].id");
        report("MEMBER", bad.getId());
        report("FEED_POST", postId);

        suspend("DAYS_7", " 반복 욕설 ");

        assertThat(reportRepository.findAll()).extracting(r -> r.getTargetType() + ":" + r.getStatus())
                .containsExactlyInAnyOrder("MEMBER:" + ReportStatus.ACTIONED, "FEED_POST:" + ReportStatus.OPEN);
        call(get("/admin/members/" + bad.getId()), adminToken)
                .andExpect(jsonPath("$.suspendedUntil").isString())
                .andExpect(jsonPath("$.receivedReportCount").value(2))
                .andExpect(jsonPath("$.openReportCount").value(1));
        call(get("/admin/members").param("keyword", "sp-bad"), adminToken)
                .andExpect(jsonPath("$.content[0].suspendedUntil").isString());
        call(get("/admin/reports").param("status", "OPEN"), adminToken)
                .andExpect(jsonPath("$.content[0].ownerSuspendedUntil").isString());

        unsuspend();
        call(get("/admin/moderation-actions").param("targetType", "MEMBER").param("targetId", bad.getId().toString()), adminToken)
                .andExpect(jsonPath("$.content", hasSize(2)));
        assertThat(actionRepository.findAll()).extracting(ModerationAction::getReason).contains("7일 · 반복 욕설");
    }

    @Test
    @DisplayName("⑦ 정지 전에 읽어 둔 회원을 뒤늦게 저장해도 정지가 풀리지 않는다")
    void staleSaveDoesNotLiftSuspension() throws Exception {
        Member stale = memberRepository.findById(bad.getId()).orElseThrow();
        suspend("DAYS_7", null);

        stale.completeOnboarding();
        memberRepository.saveAndFlush(stale);

        Member now = memberRepository.findById(bad.getId()).orElseThrow();
        assertThat(now.isOnboardingCompleted()).isTrue();
        assertThat(now.isSuspendedAt(LocalDateTime.now())).isTrue();
    }

    @Test
    @DisplayName("⑧ 정지된 그룹장을 관리자가 삭제하면 모임을 남은 멤버에게 넘긴다 — 정지가 아니면 거절")
    void adminDeleteOfSuspendedOwnerHandsOver() throws Exception {
        tx.executeWithoutResult(s -> groupMemberRepository.findByGroupIdAndMemberId(group.getId(), bad.getId())
                .orElseThrow().promoteToOwner());
        String confirm = "{\"confirmEmail\":\"" + bad.getEmail() + "\"}";

        adminDelete(confirm).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("G010"));

        suspend("PERMANENT", null);
        adminDelete(confirm).andExpect(status().isNoContent());

        assertThat(memberRepository.findById(bad.getId())).isEmpty();
        assertThat(groupMemberRepository.findByGroupIdAndMemberId(group.getId(), viewer.getId()).orElseThrow().getRole())
                .isEqualTo(GroupRole.OWNER);
    }

    private ResultActions adminDelete(String json) throws Exception {
        return call(delete("/admin/members/" + bad.getId()).contentType(MediaType.APPLICATION_JSON).content(json), adminToken);
    }

    @Autowired private org.springframework.transaction.support.TransactionTemplate tx;

    private void setUntil(LocalDateTime until) {
        tx.executeWithoutResult(s -> memberRepository.updateSuspendedUntil(bad.getId(), until));
    }

    private ResultActions suspend(String period, String reason) throws Exception {
        return suspend(bad.getId(), "{\"period\":\"" + period + "\"" + (reason == null ? "" : ",\"reason\":\"" + reason + "\"") + "}", adminToken);
    }

    private ResultActions suspend(Long id, String json, String token) throws Exception {
        return call(post("/admin/members/" + id + "/suspend").contentType(MediaType.APPLICATION_JSON).content(json), token);
    }

    private ResultActions unsuspend() throws Exception {
        return call(post("/admin/members/" + bad.getId() + "/unsuspend"), adminToken);
    }

    private void report(String type, Number id) throws Exception {
        call(post("/reports").contentType(MediaType.APPLICATION_JSON)
                .content("{\"targetType\":\"" + type + "\",\"targetId\":" + id + ",\"reason\":\"ABUSE\"}"), viewerToken)
                .andExpect(status().isNoContent());
    }

    private ResultActions feed() throws Exception {
        return call(get("/groups/" + group.getId() + "/feed"), viewerToken).andExpect(status().isOk());
    }

    private ResultActions login(Member m, String password) throws Exception {
        return open(post("/member/login").content("{\"email\":\"" + m.getEmail() + "\",\"password\":\"" + password + "\"}"));
    }

    private ResultActions reissue(String refresh) throws Exception {
        return open(post("/member/reissue").content("{\"refreshToken\":\"" + refresh + "\"}"));
    }

    /** 로그인·재발급은 IP 단위 시도 제한이 있어 부를 때마다 다른 주소로 보낸다. */
    private ResultActions open(MockHttpServletRequestBuilder req) throws Exception {
        return mockMvc.perform(req.contentType(MediaType.APPLICATION_JSON)
                .with(r -> { r.setRemoteAddr("10.67.0." + NEXT_IP.getAndIncrement()); return r; }));
    }

    private ResultActions call(MockHttpServletRequestBuilder req, String token) throws Exception {
        return mockMvc.perform(req.header("Authorization", "Bearer " + token));
    }

    private static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    private Member save(String username, UserRole role) {
        return memberRepository.saveAndFlush(Member.builder().email(username + "@test.com").username(username)
                .password(passwordEncoder.encode(PASSWORD)).role(role).build());
    }
}
