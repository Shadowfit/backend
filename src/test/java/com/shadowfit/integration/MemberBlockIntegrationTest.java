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
import com.shadowfit.repository.group.EventCheerRepository;
import com.shadowfit.repository.group.GroupEventRepository;
import com.shadowfit.repository.group.GroupMemberRepository;
import com.shadowfit.repository.group.GroupRepository;
import com.shadowfit.repository.member.MemberBlockRepository;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.repository.notification.NotificationRepository;
import com.shadowfit.repository.outbox.OutboxEventRepository;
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

import java.util.List;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 회원 차단 (문서 40 R3) — HTTP 로 통째로. 지키는 것:
 * ① 양방향: 내가 막든 상대가 나를 막든 서로의 글·응원이 피드·백필에서 빠진다
 * ② 걸러도 피드 커서가 맞다(DB 에서 거르므로 페이지가 덜 차지 않는다)
 * ③ 막힌 사람의 글에 반응·응원 404, 재촉하기·응원 보내기 404(«없는 사람» 과 같게)
 * ④ 알림함·안 읽은 수·친구 현황에서 빠지고, 모임 멤버 목록은 그대로
 * ⑤ 해제하면 돌아온다, 상대가 건 차단은 내가 못 푼다, 멱등·자기 자신 400
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:member_block;MODE=MySQL;IGNORECASE=TRUE;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "scheduling.enabled=false",
        "spring.grpc.server.enabled=false"
})
@DisplayName("회원 차단 통합테스트 (문서 40 R3)")
class MemberBlockIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private MemberRepository memberRepository;
    @Autowired private GroupRepository groupRepository;
    @Autowired private GroupMemberRepository groupMemberRepository;
    @Autowired private GroupEventRepository groupEventRepository;
    @Autowired private EventCheerRepository eventCheerRepository;
    @Autowired private MemberBlockRepository memberBlockRepository;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private OutboxEventRepository outboxEventRepository;
    @Autowired private GroupEventService groupEventService;

    private Member me, troll, friend;
    private Group group;

    @BeforeEach
    void setUp() {
        me = save("block-me");
        troll = save("block-troll");
        friend = save("block-friend");
        group = groupRepository.saveAndFlush(Group.builder().name("그룹").inviteCode("BLOCKT01").createdBy(me).build());
        join(me);
        join(troll);
        join(friend);
    }

    @AfterEach
    void tearDown() {
        memberBlockRepository.deleteAll();
        notificationRepository.deleteAll();
        outboxEventRepository.deleteAll();
        eventCheerRepository.deleteAll();
        groupEventRepository.deleteAll(groupEventRepository.findAllByGroupIdAndSeqGreaterThanOrderBySeqAsc(group.getId(), 0L));
        groupMemberRepository.findAllByGroupIdAndStatus(group.getId(), GroupMemberStatus.ACTIVE).forEach(groupMemberRepository::delete);
        groupRepository.delete(group);
        memberRepository.deleteAll(List.of(me, troll, friend));
    }

    @Test
    @DisplayName("① 내가 막으면 그 사람의 글·응원이 피드와 백필에서 빠지고, 해제하면 돌아온다")
    void blockHidesPostsAndCheers_unblockRestores() throws Exception {
        long friendSeq = publish(friend).getSeq();
        long trollSeq = publish(troll).getSeq();
        cheer(troll, friendSeq, "ㅋㅋ").andExpect(status().isOk());
        cheer(me, friendSeq, "화이팅").andExpect(status().isOk());

        call(post("/blocks/" + troll.getId()), me).andExpect(status().isNoContent());

        feed(me, null, 20)
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].seq").value(friendSeq))
                .andExpect(jsonPath("$.items[0].cheers", hasSize(1)))
                .andExpect(jsonPath("$.items[0].cheers[0].message").value("화이팅"));
        call(get("/groups/" + group.getId() + "/events").param("afterSeq", "0"), me)
                .andExpect(jsonPath("$[*].seq", containsInAnyOrder((int) friendSeq)));
        // 막히지 않은 친구에게는 그대로 다 보인다
        feed(friend, null, 20).andExpect(jsonPath("$.items", hasSize(2)));

        call(delete("/blocks/" + troll.getId()), me).andExpect(status().isNoContent());
        feed(me, null, 20).andExpect(jsonPath("$.items", hasSize(2)));
        call(get("/blocks"), me).andExpect(jsonPath("$", hasSize(0)));
        // 해제 후 trollSeq 가 다시 보인다
        feed(me, null, 20).andExpect(jsonPath("$.items[0].seq").value(trollSeq));
    }

    @Test
    @DisplayName("① 양방향 — 상대가 나를 막아도 서로 안 보인다. 그 차단은 내가 못 푼다")
    void blockIsBidirectional_andOnlyBlockerCanUnblock() throws Exception {
        publish(me);
        publish(troll);

        call(post("/blocks/" + me.getId()), troll).andExpect(status().isNoContent());

        feed(me, null, 20).andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].senderId").value(me.getId()));
        feed(troll, null, 20).andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].senderId").value(troll.getId()));
        call(get("/blocks"), me).andExpect(jsonPath("$", hasSize(0))); // 내가 막은 목록에는 없다

        call(delete("/blocks/" + troll.getId()), me).andExpect(status().isNoContent()); // 멱등 — 하지만 아무것도 안 풀린다
        feed(me, null, 20).andExpect(jsonPath("$.items", hasSize(1)));
    }

    @Test
    @DisplayName("② 걸러도 커서가 맞다 — 막힌 글이 사이사이 섞여도 페이지가 꽉 차고 반복·누락이 없다")
    void cursorStaysCorrectWithHiddenRows() throws Exception {
        // seq: 1 friend, 2 troll, 3 friend, 4 troll, 5 friend
        for (int i = 0; i < 5; i++) {
            publish(i % 2 == 0 ? friend : troll);
        }
        call(post("/blocks/" + troll.getId()), me).andExpect(status().isNoContent());

        feed(me, null, 2)
                .andExpect(jsonPath("$.items[*].seq", containsInAnyOrder(5, 3)))
                .andExpect(jsonPath("$.nextBeforeSeq").value(3));
        feed(me, 3L, 2)
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].seq").value(1))
                .andExpect(jsonPath("$.nextBeforeSeq", nullValue()));
    }

    @Test
    @DisplayName("③ 막힌 사람의 글에 반응·응원은 404, 재촉하기·응원 보내기도 404 — 어느 방향이든")
    void interactionsWithBlockedAreNotFound() throws Exception {
        long trollSeq = publish(troll).getSeq();
        call(post("/blocks/" + troll.getId()), me).andExpect(status().isNoContent());

        call(put("/groups/" + group.getId() + "/events/" + trollSeq + "/reactions/HEART"), me)
                .andExpect(status().isNotFound());
        cheer(me, trollSeq, "응원").andExpect(status().isNotFound());

        call(post("/friends/" + troll.getId() + "/nudge"), me).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("U001"));
        // 막힌 쪽에서 거는 것도 같은 404 — 차단 사실을 알 수 없다
        call(post("/friends/" + me.getId() + "/nudge"), troll).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("U001"));
        call(post("/friends/" + me.getId() + "/cheer").contentType(MediaType.APPLICATION_JSON)
                .content("{\"message\":\"hi\"}"), troll).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("④ 차단 전에 받은 알림도 알림함·안 읽은 수에서 빠지고, 친구 현황에서 빠진다. 모임 멤버 목록은 그대로")
    void notificationsAndFriendsHidden_groupMembersKept() throws Exception {
        call(post("/friends/" + me.getId() + "/nudge"), troll).andExpect(status().isCreated());
        call(post("/friends/" + me.getId() + "/nudge"), friend).andExpect(status().isCreated());
        call(get("/notifications/unread-count"), me).andExpect(jsonPath("$.count").value(2));

        call(post("/blocks/" + troll.getId()), me).andExpect(status().isNoContent());

        call(get("/notifications"), me)
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.content[0].senderId").value(friend.getId()))
                .andExpect(jsonPath("$.totalElements").value(1));
        call(get("/notifications/unread-count"), me).andExpect(jsonPath("$.count").value(1));
        call(get("/friends"), me)
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].memberId").value(friend.getId()));
        call(get("/groups/" + group.getId() + "/members/status"), me)
                .andExpect(jsonPath("$", hasSize(3)));
    }

    @Test
    @DisplayName("⑤ 차단은 멱등, 자기 자신 400(BL001), 없는 회원 404, 목록은 내가 막은 사람")
    void blockApiContract() throws Exception {
        call(post("/blocks/" + troll.getId()), me).andExpect(status().isNoContent());
        call(post("/blocks/" + troll.getId()), me).andExpect(status().isNoContent());
        call(post("/blocks/" + me.getId()), me).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BL001"));
        call(post("/blocks/999999"), me).andExpect(status().isNotFound());

        call(get("/blocks"), me)
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].memberId").value(troll.getId()))
                .andExpect(jsonPath("$[0].username").value("block-troll"))
                .andExpect(jsonPath("$[0].blockedAt").exists());
    }

    private GroupEvent publish(Member sender) {
        return groupEventService.publish(group.getId(), sender.getId(), GroupEventTypes.SESSION_COMPLETED, "{}");
    }

    private ResultActions feed(Member who, Long beforeSeq, int size) throws Exception {
        MockHttpServletRequestBuilder req = get("/groups/" + group.getId() + "/feed").param("size", String.valueOf(size));
        if (beforeSeq != null) {
            req = req.param("beforeSeq", String.valueOf(beforeSeq));
        }
        return call(req, who);
    }

    private ResultActions cheer(Member who, long seq, String message) throws Exception {
        return call(put("/groups/" + group.getId() + "/events/" + seq + "/cheers")
                .contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"" + message + "\"}"), who);
    }

    private ResultActions call(MockHttpServletRequestBuilder req, Member who) throws Exception {
        return mockMvc.perform(req.header("Authorization", "Bearer " + tokenFor(who)));
    }

    private Member save(String username) {
        return memberRepository.saveAndFlush(Member.builder().email(username + "@test.com").username(username)
                .password(passwordEncoder.encode("password123")).role(UserRole.USER).build());
    }

    private void join(Member m) {
        groupMemberRepository.saveAndFlush(GroupMember.builder()
                .group(group).member(m).role(GroupRole.MEMBER).status(GroupMemberStatus.ACTIVE).build());
    }

    private String tokenFor(Member member) {
        CustomUserInfoDto info = CustomUserInfoDto.builder().email(member.getEmail()).role(member.getRole()).build();
        return jwtUtil.createAccessToken(info);
    }
}
