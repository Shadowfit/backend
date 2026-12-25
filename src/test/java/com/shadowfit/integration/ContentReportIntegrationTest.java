package com.shadowfit.integration;

import com.shadowfit.dto.login.CustomUserInfoDto;
import com.shadowfit.global.security.jwt.JwtUtil;
import com.shadowfit.model.group.Group;
import com.shadowfit.model.group.GroupEvent;
import com.shadowfit.model.group.GroupEventTypes;
import com.shadowfit.model.group.GroupMember;
import com.shadowfit.model.group.GroupMemberStatus;
import com.shadowfit.model.group.GroupRole;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.model.moderation.ModerationStatus;
import com.shadowfit.model.moderation.ReportStatus;
import com.shadowfit.repository.group.EventCheerRepository;
import com.shadowfit.repository.group.GroupEventRepository;
import com.shadowfit.repository.group.GroupMemberRepository;
import com.shadowfit.repository.group.GroupRepository;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.repository.moderation.ContentReportRepository;
import com.shadowfit.repository.moderation.ModerationActionRepository;
import com.shadowfit.service.group.GroupEventService;
import io.micrometer.core.instrument.MeterRegistry;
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

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 신고·자동 숨김·관리자 처리 (문서 40 R1·R2·R4) — HTTP 로 통째로. 지키는 것:
 * ① 신고한 사람에게는 1건부터 안 보이고, 다른 사람에게는 그대로 ② 서로 다른 3명째에 모두에게서 숨김(같은 사람 두 번은 1명)
 * ③ 응원도 같은 규칙 ④ 사용자 신고는 자동 숨김 없이 검토만, 모임을 같이 안 하면 404
 * ⑤ 자기 것 400, 작성자 없는 글 400, 다른 모임 404 ⑥ 관리자 목록·삭제·복구·조치 기록, MEMBER 삭제 400, 일반 회원 403
 * ⑦ 검토 대기 지표가 자동 숨김을 센다
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:content_report;MODE=MySQL;IGNORECASE=TRUE;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "scheduling.enabled=false",
        "spring.grpc.server.enabled=false"
})
@DisplayName("신고·자동 숨김·관리자 처리 통합테스트 (문서 40 R1·R2·R4)")
class ContentReportIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private MemberRepository memberRepository;
    @Autowired private GroupRepository groupRepository;
    @Autowired private GroupMemberRepository groupMemberRepository;
    @Autowired private GroupEventRepository groupEventRepository;
    @Autowired private EventCheerRepository eventCheerRepository;
    @Autowired private ContentReportRepository reportRepository;
    @Autowired private ModerationActionRepository actionRepository;
    @Autowired private GroupEventService groupEventService;
    @Autowired private MeterRegistry meterRegistry;

    private Member author, r1, r2, r3, viewer, outsider, admin;
    private Group group, otherGroup;
    private final List<Group> groups = new ArrayList<>();

    @BeforeEach
    void setUp() {
        author = save("rp-author", UserRole.USER);
        r1 = save("rp-r1", UserRole.USER);
        r2 = save("rp-r2", UserRole.USER);
        r3 = save("rp-r3", UserRole.USER);
        viewer = save("rp-viewer", UserRole.USER);
        outsider = save("rp-outsider", UserRole.USER);
        admin = save("rp-admin", UserRole.ADMIN);
        group = newGroup("REPORT01", author);
        for (Member m : List.of(author, r1, r2, r3, viewer)) {
            join(group, m);
        }
        otherGroup = newGroup("REPORT02", outsider);
        join(otherGroup, outsider);
    }

    @AfterEach
    void tearDown() {
        actionRepository.deleteAll();
        reportRepository.deleteAll();
        eventCheerRepository.deleteAll();
        for (Group g : groups) {
            groupEventRepository.deleteAll(groupEventRepository.findAllByGroupIdAndSeqGreaterThanOrderBySeqAsc(g.getId(), 0L));
            groupMemberRepository.findAllByGroupIdAndStatus(g.getId(), GroupMemberStatus.ACTIVE).forEach(groupMemberRepository::delete);
            groupRepository.delete(g);
        }
        groups.clear();
        memberRepository.deleteAll(List.of(author, r1, r2, r3, viewer, outsider, admin));
    }

    @Test
    @DisplayName("① 신고한 사람에게만 바로 안 보이고, 다시 신고해도 한 건(멱등)")
    void reporterSeesItGoneImmediately() throws Exception {
        long seq = publish(author).getSeq();
        long postId = postId(seq);

        report(r1, "FEED_POST", postId, "SPAM").andExpect(status().isNoContent());
        report(r1, "FEED_POST", postId, "ABUSE").andExpect(status().isNoContent());

        feed(r1).andExpect(jsonPath("$.items", hasSize(0)));
        feed(viewer).andExpect(jsonPath("$.items", hasSize(1)));
        assertThat(reportRepository.count()).isEqualTo(1);
        // 신고한 글에는 반응을 못 단다 — 안 보이는 글이므로 404
        call(put("/groups/" + group.getId() + "/events/" + seq + "/reactions/HEART"), r1).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("② 서로 다른 3명째에 모두에게서 숨김 — 2명까지는 다른 사람에게 보인다. 관리자 목록·지표에 잡힌다")
    void thirdDistinctReporterHidesForEveryone() throws Exception {
        long postId = postId(publish(author).getSeq());
        double pendingBefore = gauge("shadowfit.moderation.pending");

        report(r1, "FEED_POST", postId, "SPAM");
        report(r2, "FEED_POST", postId, "ABUSE");
        feed(viewer).andExpect(jsonPath("$.items", hasSize(1)));

        report(r3, "FEED_POST", postId, "ABUSE").andExpect(status().isNoContent());

        feed(viewer).andExpect(jsonPath("$.items", hasSize(0)));
        feed(author).andExpect(jsonPath("$.items", hasSize(0)));
        assertThat(groupEventRepository.findById(postId).orElseThrow().getModerationStatus()).isEqualTo(ModerationStatus.HIDDEN);
        assertThat(gauge("shadowfit.moderation.pending")).isEqualTo(pendingBefore + 1);

        call(get("/admin/reports"), admin)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.content[0].targetType").value("FEED_POST"))
                .andExpect(jsonPath("$.content[0].targetId").value(postId))
                .andExpect(jsonPath("$.content[0].ownerId").value(author.getId()))
                .andExpect(jsonPath("$.content[0].groupName").value("그룹-REPORT01"))
                .andExpect(jsonPath("$.content[0].text").value("캡션"))
                .andExpect(jsonPath("$.content[0].moderationStatus").value("HIDDEN"))
                .andExpect(jsonPath("$.content[0].reportCount").value(3))
                .andExpect(jsonPath("$.content[0].reasons.ABUSE").value(2))
                .andExpect(jsonPath("$.content[0].reasons.SPAM").value(1));
    }

    @Test
    @DisplayName("③ 응원도 같은 규칙 — 신고자에게서 바로 빠지고, 3명째에 모두에게서 숨김")
    void cheersFollowTheSameRule() throws Exception {
        long seq = publish(viewer).getSeq();
        cheer(author, seq, "별로네").andExpect(status().isOk());
        long cheerId = eventCheerRepository.findAll().get(0).getId();

        report(r1, "CHEER", cheerId, "ABUSE");
        feed(r1).andExpect(jsonPath("$.items[0].cheers", hasSize(0)));
        feed(viewer).andExpect(jsonPath("$.items[0].cheers", hasSize(1)));

        report(r2, "CHEER", cheerId, "ABUSE");
        report(r3, "CHEER", cheerId, "ABUSE");
        feed(viewer).andExpect(jsonPath("$.items[0].cheers", hasSize(0)));
    }

    @Test
    @DisplayName("신고된 응원은 작성자가 고치거나 지워도 관리자가 신고 당시 문구를 본다")
    void reportedCheerTextSurvivesEditAndDelete() throws Exception {
        long seq = publish(viewer).getSeq();
        cheer(author, seq, "별로네");
        long cheerId = eventCheerRepository.findAll().get(0).getId();
        report(r1, "CHEER", cheerId, "ABUSE");

        cheer(author, seq, "화이팅").andExpect(status().isOk());
        report(r2, "CHEER", cheerId, "ABUSE");
        report(r3, "CHEER", cheerId, "ABUSE");
        call(get("/admin/reports"), admin)
                .andExpect(jsonPath("$.content[0].text").value("화이팅"))
                .andExpect(jsonPath("$.content[0].reportedTexts").value(org.hamcrest.Matchers.contains("별로네", "화이팅")));

        call(delete("/groups/" + group.getId() + "/events/" + seq + "/cheers"), author).andExpect(status().isOk());
        call(get("/admin/reports"), admin)
                .andExpect(jsonPath("$.content[0].targetExists").value(false))
                .andExpect(jsonPath("$.content[0].reportedTexts").value(org.hamcrest.Matchers.contains("별로네", "화이팅")));

        // 닫은 뒤에도 «기각» 목록에서 볼 수 있다 — 무엇을 보고 판단했는지가 남는다
        call(post("/admin/reports/targets/CHEER/" + cheerId + "/restore"), admin).andExpect(status().isNoContent());
        call(get("/admin/reports").param("status", "DISMISSED"), admin)
                .andExpect(jsonPath("$.content[0].reportedTexts").value(org.hamcrest.Matchers.contains("별로네", "화이팅")));
    }

    @Test
    @DisplayName("③-2 숨겨진 응원은 작성자가 지우고 다시 써도 숨겨져 있다 — 관리자가 복구해야 보인다")
    void hiddenCheerStaysHiddenAfterRewrite() throws Exception {
        long seq = publish(viewer).getSeq();
        long cheerId = hiddenCheer(seq);

        uncheer(author, seq).andExpect(status().isOk());
        cheer(author, seq, "다시 쓴 문구").andExpect(status().isOk());
        feed(viewer).andExpect(jsonPath("$.items[0].cheers", hasSize(0)));

        call(post("/admin/reports/targets/CHEER/" + cheerId + "/restore"), admin).andExpect(status().is2xxSuccessful());
        feed(viewer).andExpect(jsonPath("$.items[0].cheers", hasSize(1)))
                .andExpect(jsonPath("$.items[0].cheers[0].message").value("다시 쓴 문구"));
    }

    @Test
    @DisplayName("③-3 관리자가 삭제한 응원도 지우고 다시 써서 되살릴 수 없다")
    void removedCheerStaysRemovedAfterRewrite() throws Exception {
        long seq = publish(viewer).getSeq();
        long cheerId = hiddenCheer(seq);
        call(post("/admin/reports/targets/CHEER/" + cheerId + "/remove"), admin).andExpect(status().is2xxSuccessful());

        uncheer(author, seq).andExpect(status().isOk());
        cheer(author, seq, "다시 쓴 문구").andExpect(status().isOk());

        feed(viewer).andExpect(jsonPath("$.items[0].cheers", hasSize(0)));
    }

    @Test
    @DisplayName("③-6 신고 1~2건인 응원을 지우고 다시 써도 신고 수가 이어지고, 신고한 사람에게는 안 보인다")
    void reportsSurviveRewrite() throws Exception {
        long seq = publish(viewer).getSeq();
        cheer(author, seq, "신고될 문구").andExpect(status().isOk());
        long cheerId = eventCheerRepository.findAll().get(0).getId();
        report(r1, "CHEER", cheerId, "ABUSE").andExpect(status().isNoContent());
        report(r2, "CHEER", cheerId, "ABUSE").andExpect(status().isNoContent());

        uncheer(author, seq).andExpect(status().isOk());
        feed(viewer).andExpect(jsonPath("$.items[0].cheers", hasSize(0)));
        report(r3, "CHEER", cheerId, "ABUSE").andExpect(status().isNotFound());
        cheer(author, seq, "다시 쓴 문구").andExpect(status().isOk());

        feed(viewer).andExpect(jsonPath("$.items[0].cheers", hasSize(1)));
        feed(r1).andExpect(jsonPath("$.items[0].cheers", hasSize(0)));
        report(r3, "CHEER", eventCheerRepository.findAll().get(0).getId(), "ABUSE").andExpect(status().isNoContent());
        feed(viewer).andExpect(jsonPath("$.items[0].cheers", hasSize(0)));
    }

    @Test
    @DisplayName("③-7 신고가 없는 응원은 지우면 행도 지워진다")
    void unreportedCheerIsDeleted() throws Exception {
        long seq = publish(viewer).getSeq();
        cheer(author, seq, "화이팅").andExpect(status().isOk());

        uncheer(author, seq).andExpect(status().isOk());

        assertThat(eventCheerRepository.count()).isZero();
    }

    @Test
    @DisplayName("③-5 숨겨진 뒤 작성자가 지운 응원도 «삭제» 로 닫을 수 있고, 그 뒤 다시 써도 안 보인다")
    void withdrawnCheerCanBeRemoved() throws Exception {
        long seq = publish(viewer).getSeq();
        long cheerId = hiddenCheer(seq);
        uncheer(author, seq).andExpect(status().isOk());

        call(post("/admin/reports/targets/CHEER/" + cheerId + "/remove"), admin).andExpect(status().is2xxSuccessful());
        assertThat(reportRepository.findAll()).allMatch(r -> r.getStatus() == ReportStatus.ACTIONED);
        cheer(author, seq, "다시 쓴 문구").andExpect(status().isOk());
        feed(viewer).andExpect(jsonPath("$.items[0].cheers", hasSize(0)));
    }

    @Test
    @DisplayName("③-4 숨겨진 뒤 작성자가 지운 응원은 관리자가 복구해도 다시 보이지 않고, 새로 쓰면 보인다")
    void withdrawnCheerDoesNotComeBackOnRestore() throws Exception {
        long seq = publish(viewer).getSeq();
        long cheerId = hiddenCheer(seq);
        uncheer(author, seq).andExpect(status().isOk());
        call(get("/admin/reports"), admin)
                .andExpect(jsonPath("$.content[0].targetExists").value(false))
                .andExpect(jsonPath("$.content[0].moderationStatus").value("HIDDEN"));

        call(post("/admin/reports/targets/CHEER/" + cheerId + "/restore"), admin).andExpect(status().is2xxSuccessful());
        feed(viewer).andExpect(jsonPath("$.items[0].cheers", hasSize(0)));
        assertThat(eventCheerRepository.findById(cheerId).orElseThrow().getMessage()).as("지운 문구는 응원에 남기지 않는다").isEmpty();

        cheer(author, seq, "새 응원").andExpect(status().isOk());
        feed(viewer).andExpect(jsonPath("$.items[0].cheers", hasSize(1)));
        feed(r1).andExpect(jsonPath("$.items[0].cheers", hasSize(0))); // 신고한 사람에게는 계속 안 보인다
    }

    @Test
    @DisplayName("피드가 내려주는 글·응원 id 로 그대로 신고할 수 있다 — 앱이 아는 id 는 이것뿐이다")
    void feedCarriesReportableIds() throws Exception {
        // 다른 모임에 글을 먼저 하나 둔다 — 글 id 와 seq 가 우연히 같아 통과하는 일을 막는다.
        groupEventService.publish(otherGroup.getId(), outsider.getId(), GroupEventTypes.SESSION_SHARED, "{}");
        long seq = publish(author).getSeq();
        cheer(viewer, seq, "좋아요").andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(eventCheerRepository.findAll().get(0).getId()));

        String body = feed(r1).andReturn().getResponse().getContentAsString();
        long postId = ((Number) com.jayway.jsonpath.JsonPath.read(body, "$.items[0].id")).longValue();
        long cheerId = ((Number) com.jayway.jsonpath.JsonPath.read(body, "$.items[0].cheers[0].id")).longValue();
        assertThat(postId).isEqualTo(postId(seq)).isNotEqualTo(seq);

        report(r1, "CHEER", cheerId, "ABUSE").andExpect(status().isNoContent());
        feed(r1).andExpect(jsonPath("$.items[0].cheers", hasSize(0)));
        report(r1, "FEED_POST", postId, "SPAM").andExpect(status().isNoContent());
        feed(r1).andExpect(jsonPath("$.items", hasSize(0)));
    }

    @Test
    @DisplayName("④ 사용자 신고는 자동 숨김이 없다(검토만). 모임을 같이 안 하면 404, 자기 자신 400")
    void memberReports() throws Exception {
        report(r1, "MEMBER", author.getId(), "HATE").andExpect(status().isNoContent());
        report(r2, "MEMBER", author.getId(), "HATE");
        report(r3, "MEMBER", author.getId(), "HATE");
        feed(viewer); // 아무 영향 없음 — 사용자는 숨기지 않는다
        call(get("/admin/reports").param("targetType", "MEMBER"), admin)
                .andExpect(jsonPath("$.content[0].targetId").value(author.getId()))
                .andExpect(jsonPath("$.content[0].reportCount").value(3))
                .andExpect(jsonPath("$.content[0].text").value("rp-author"));

        report(r1, "MEMBER", outsider.getId(), "HATE").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RP004"));
        report(r1, "MEMBER", r1.getId(), "HATE").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RP001"));
    }

    @Test
    @DisplayName("⑤ 내 글 400(RP001), 작성자 없는 글 400(RP002), 다른 모임 글 404(RP004), 사유 누락 400")
    void invalidTargets() throws Exception {
        long mine = postId(publish(r1).getSeq());
        report(r1, "FEED_POST", mine, "SPAM").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("RP001"));

        GroupEvent system = groupEventService.publish(group.getId(), null, GroupEventTypes.MEMBER_JOINED, "{}");
        report(r1, "FEED_POST", postId(system.getSeq()), "SPAM").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RP002"));

        GroupEvent elsewhere = groupEventService.publish(otherGroup.getId(), outsider.getId(), GroupEventTypes.SESSION_SHARED, "{}");
        report(r1, "FEED_POST", elsewhere.getId(), "SPAM").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RP004"));

        call(post("/reports").contentType(MediaType.APPLICATION_JSON)
                .content("{\"targetType\":\"FEED_POST\",\"targetId\":" + mine + "}"), r2).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("⑥ 관리자 — 삭제하면 REMOVED·신고 ACTIONED·조치 기록, 복구하면 다시 보이고 DISMISSED. MEMBER 삭제 400, 일반 회원 403")
    void adminRemoveRestore() throws Exception {
        long postId = postId(publish(author).getSeq());
        report(r1, "FEED_POST", postId, "SEXUAL");

        call(post("/admin/reports/targets/FEED_POST/" + postId + "/remove").contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"음란물\"}"), admin).andExpect(status().isNoContent());
        assertThat(groupEventRepository.findById(postId).orElseThrow().getModerationStatus()).isEqualTo(ModerationStatus.REMOVED);
        assertThat(reportRepository.findAll()).allMatch(r -> r.getStatus() == ReportStatus.ACTIONED
                && "rp-admin@test.com".equals(r.getResolvedBy()));
        feed(viewer).andExpect(jsonPath("$.items", hasSize(0)));
        call(get("/admin/reports"), admin).andExpect(jsonPath("$.content", hasSize(0)));
        call(get("/admin/reports").param("status", "ACTIONED"), admin).andExpect(jsonPath("$.content", hasSize(1)));

        call(post("/admin/reports/targets/FEED_POST/" + postId + "/restore"), admin).andExpect(status().isNoContent());
        assertThat(groupEventRepository.findById(postId).orElseThrow().getModerationStatus()).isNull();
        feed(viewer).andExpect(jsonPath("$.items", hasSize(1)));
        feed(r1).andExpect(jsonPath("$.items", hasSize(0))); // 신고한 사람에게는 계속 안 보인다

        call(get("/admin/moderation-actions").param("targetType", "FEED_POST").param("targetId", String.valueOf(postId)), admin)
                .andExpect(jsonPath("$.content", hasSize(2)))
                .andExpect(jsonPath("$.content[0].action").value("RESTORE_CONTENT"))
                .andExpect(jsonPath("$.content[1].action").value("REMOVE_CONTENT"))
                .andExpect(jsonPath("$.content[1].reason").value("음란물"))
                .andExpect(jsonPath("$.content[1].adminEmail").value("rp-admin@test.com"));

        call(post("/admin/reports/targets/MEMBER/" + author.getId() + "/remove"), admin).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RP003"));
        call(get("/admin/reports"), viewer).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("⑥ 기각된 신고는 다음 자동 숨김 판정에 안 센다")
    void dismissedReportsDoNotCount() throws Exception {
        long postId = postId(publish(author).getSeq());
        report(r1, "FEED_POST", postId, "SPAM");
        report(r2, "FEED_POST", postId, "SPAM");
        call(post("/admin/reports/targets/FEED_POST/" + postId + "/restore"), admin).andExpect(status().isNoContent());

        report(r3, "FEED_POST", postId, "SPAM");

        assertThat(groupEventRepository.findById(postId).orElseThrow().getModerationStatus()).isNull();
        feed(viewer).andExpect(jsonPath("$.items", hasSize(1)));
    }

    private GroupEvent publish(Member sender) {
        return groupEventService.publish(group.getId(), sender.getId(), GroupEventTypes.SESSION_SHARED,
                "{\"caption\":\"캡션\",\"photoUrl\":null}");
    }

    private long postId(long seq) {
        return groupEventRepository.findByGroupIdAndSeq(group.getId(), seq).orElseThrow().getId();
    }

    private double gauge(String name) {
        return meterRegistry.get(name).gauge().value();
    }

    private ResultActions report(Member who, String type, long targetId, String reason) throws Exception {
        return call(post("/reports").contentType(MediaType.APPLICATION_JSON)
                .content("{\"targetType\":\"" + type + "\",\"targetId\":" + targetId + ",\"reason\":\"" + reason + "\"}"), who);
    }

    private ResultActions feed(Member who) throws Exception {
        return call(get("/groups/" + group.getId() + "/feed").param("size", "20"), who);
    }

    private ResultActions cheer(Member who, long seq, String message) throws Exception {
        return call(put("/groups/" + group.getId() + "/events/" + seq + "/cheers")
                .contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"" + message + "\"}"), who);
    }

    private ResultActions uncheer(Member who, long seq) throws Exception {
        return call(delete("/groups/" + group.getId() + "/events/" + seq + "/cheers"), who);
    }

    /** author 가 단 응원을 세 명이 신고해 숨겨진 상태로 만든다. */
    private long hiddenCheer(long seq) throws Exception {
        cheer(author, seq, "신고될 문구").andExpect(status().isOk());
        long id = eventCheerRepository.findAll().get(0).getId();
        for (Member r : List.of(r1, r2, r3)) {
            report(r, "CHEER", id, "ABUSE").andExpect(status().isNoContent());
        }
        return id;
    }

    private ResultActions call(MockHttpServletRequestBuilder req, Member who) throws Exception {
        return mockMvc.perform(req.header("Authorization", "Bearer " + tokenFor(who)));
    }

    private Member save(String username, UserRole role) {
        return memberRepository.saveAndFlush(Member.builder().email(username + "@test.com").username(username)
                .password(passwordEncoder.encode("password123")).role(role).build());
    }

    private Group newGroup(String code, Member creator) {
        Group g = groupRepository.saveAndFlush(Group.builder().name("그룹-" + code).inviteCode(code).createdBy(creator).build());
        groups.add(g);
        return g;
    }

    private void join(Group g, Member m) {
        groupMemberRepository.saveAndFlush(GroupMember.builder()
                .group(g).member(m).role(GroupRole.MEMBER).status(GroupMemberStatus.ACTIVE).build());
    }

    private String tokenFor(Member member) {
        CustomUserInfoDto info = CustomUserInfoDto.builder().email(member.getEmail()).role(member.getRole()).build();
        return jwtUtil.createAccessToken(info);
    }
}
