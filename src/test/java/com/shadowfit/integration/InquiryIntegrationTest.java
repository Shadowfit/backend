package com.shadowfit.integration;

import com.jayway.jsonpath.JsonPath;
import com.shadowfit.dto.login.CustomUserInfoDto;
import com.shadowfit.model.inquiry.Inquiry;
import com.shadowfit.model.inquiry.InquiryCategory;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.SelectedPersona;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.repository.inquiry.InquiryRepository;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.global.security.jwt.JwtUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 1:1 문의(문서 42) — HTTP 로 통째로. 지키는 것:
 * ① 보낸 문의에 관리자가 답하면 회원에게 보이고, 읽으면 «안 읽음» 이 사라지고, 답을 고치면 다시 뜬다
 * ② 남의 문의는 안 보이고 남의 답변을 읽음으로 못 바꾼다. 답한 관리자는 회원에게 안 나간다 ③ 화면에서 본 뒤에 고쳐진 답은 안 읽음으로 남는다
 * ④ 답변 대기 5건·하루 10건 ⑤ 일반 회원은 관리자 목록·답변 403, 로그인 안 하면 401 ⑥ 빈 내용·긴 내용·없는 문의 ⑦ 탈퇴하면 지워진다
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "scheduling.enabled=false",
        "spring.grpc.server.enabled=false"
})
@DisplayName("1:1 문의 통합테스트 (문서 42)")
class InquiryIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private MemberRepository memberRepository;
    @Autowired private InquiryRepository inquiryRepository;

    private final List<Member> saved = new ArrayList<>();
    private Member me;
    private String mine, other, admin;

    @BeforeEach
    void setUp() {
        me = save("iq-me", UserRole.USER);
        mine = token(me);
        other = token(save("iq-other", UserRole.USER));
        admin = token(save("iq-admin", UserRole.ADMIN));
    }

    @AfterEach
    void tearDown() {
        inquiryRepository.deleteAll();
        memberRepository.deleteAll(saved);
        saved.clear();
    }

    @Test
    @DisplayName("① 답변이 오면 보이고, 읽으면 표시가 사라지고, 답을 고치면 다시 뜬다")
    void answerRoundTrip() throws Exception {
        long id = send(mine, "  횟수가 안 세져요  ");
        call(get("/inquiries"), mine).andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].content").value("횟수가 안 세져요"))
                .andExpect(jsonPath("$[0].answer").value(nullValue()))
                .andExpect(jsonPath("$[0].unread").value(false));
        call(get("/admin/inquiries"), admin).andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(id))
                .andExpect(jsonPath("$.content[0].email").value("iq-me@example.test"));

        answer(id, "카메라를 옆에 두고 다시 해 주세요").andExpect(status().isNoContent());
        unread(mine, 1);
        call(get("/admin/inquiries"), admin).andExpect(jsonPath("$.totalElements").value(0));
        call(get("/admin/inquiries").param("status", "ANSWERED"), admin)
                .andExpect(jsonPath("$.content[0].answeredBy").value("iq-admin@example.test"))
                .andExpect(jsonPath("$.content[0].answerRead").value(false));

        read(mine, answeredAt()).andExpect(status().isNoContent());
        read(mine, answeredAt()).andExpect(status().isNoContent());
        unread(mine, 0);
        call(get("/inquiries"), mine).andExpect(jsonPath("$[0].unread").value(false));

        answer(id, "고친 답변").andExpect(status().isNoContent());
        unread(mine, 1);
        call(get("/inquiries"), mine).andExpect(jsonPath("$[0].answer").value("고친 답변"));
    }

    @Test
    @DisplayName("② 남의 문의는 안 보이고, 답한 관리자는 회원에게 안 나간다")
    void privateToOwner() throws Exception {
        long id = send(mine, "내 문의");
        answer(id, "답변").andExpect(status().isNoContent());
        call(get("/inquiries"), other).andExpect(jsonPath("$", hasSize(0)));
        read(other, "2099-01-01T00:00:00").andExpect(status().isNoContent());
        read(mine, "-999999999-01-01T00:00:00").andExpect(status().isNoContent());
        unread(mine, 1);
        String body = call(get("/inquiries"), mine).andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("iq-admin").doesNotContain("answeredBy");
    }

    @Test
    @DisplayName("③ 화면에서 본 뒤에 달린 답은 안 읽음으로 남는다")
    void answerAfterSeenStaysUnread() throws Exception {
        long id = send(mine, "문의");
        answer(id, "답변").andExpect(status().isNoContent());
        read(mine, inquiryRepository.findById(id).orElseThrow().getAnsweredAt().minusSeconds(1).toString()).andExpect(status().isNoContent());
        unread(mine, 1);
    }

    @Test
    @DisplayName("④ 답변 대기 5건, 하루 10건까지 — 다른 사람에게는 영향이 없다")
    void limits() throws Exception {
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 5; i++) ids.add(send(mine, "문의 " + i));
        tryCreate(mine, "BUG", "여섯 번째").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("IQ001"));
        send(other, "다른 사람");

        for (Long id : ids) answer(id, "답변").andExpect(status().isNoContent());
        for (int i = 0; i < 5; i++) answer(send(mine, "또 문의 " + i), "답변").andExpect(status().isNoContent());
        tryCreate(mine, "BUG", "열한 번째").andExpect(status().isConflict());

        Inquiry old = new Inquiry(memberRepository.findByEmail("iq-other@example.test").orElseThrow(), InquiryCategory.BUG, "어제", null,
                LocalDateTime.now().minusDays(2));
        inquiryRepository.save(old);
        call(get("/admin/inquiries"), admin).andExpect(jsonPath("$.totalElements").value(2));
    }

    @Test
    @DisplayName("⑤ 일반 회원은 관리자 API 403, 로그인하지 않으면 401")
    void authorization() throws Exception {
        long id = send(mine, "문의");
        call(get("/admin/inquiries"), mine).andExpect(status().isForbidden());
        call(json(put("/admin/inquiries/" + id + "/answer"), "{\"answer\":\"셀프 답변\"}"), mine).andExpect(status().isForbidden());
        mockMvc.perform(get("/inquiries")).andExpect(status().isUnauthorized());
        mockMvc.perform(json(post("/inquiries"), "{}")).andExpect(status().isUnauthorized());
        assertThat(inquiryRepository.findById(id).orElseThrow().getAnswer()).isNull();
    }

    @Test
    @DisplayName("⑥ 빈 내용·1000자 넘는 내용·모르는 종류는 400, 없는 문의는 404, 너무 큰 쪽 번호도 500 이 아니다")
    void badInput() throws Exception {
        tryCreate(mine, "BUG", "   ").andExpect(status().isBadRequest());
        tryCreate(mine, "BUG", "가".repeat(1001)).andExpect(status().isBadRequest());
        tryCreate(mine, "NOPE", "내용").andExpect(status().isBadRequest());
        tryCreate(mine, "BUG", "가".repeat(1000)).andExpect(status().isCreated());
        answer(999_999L, "답변").andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("IQ002"));
        call(get("/admin/inquiries").param("page", String.valueOf(Integer.MAX_VALUE)), admin)
                .andExpect(status().isOk()).andExpect(jsonPath("$.content", hasSize(0)));
    }

    @Test
    @DisplayName("⑧ 기기 정보는 관리자에게만 보이고, 없어도 받고, 정한 모양이 아니면 400 이다 (#1507)")
    void diagnostics() throws Exception {
        withDiagnostics("{\"appVersion\":\"1.0.0\",\"os\":\"Android 14\",\"device\":\"SM-S918N\",\"poseModel\":\"lite\","
                + "\"fps\":8.4,\"network\":\"wifi\",\"errorId\":\"3f2a-01\"}").andExpect(status().isCreated())
                .andExpect(jsonPath("$.diagnostics").doesNotExist());
        withDiagnostics("{\"os\":\"iOS 18.1\"}").andExpect(status().isCreated());
        send(mine, "옛 앱에서 보낸 문의");
        call(get("/admin/inquiries"), admin).andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].diagnostics.device").value("SM-S918N"))
                .andExpect(jsonPath("$.content[0].diagnostics.fps").value(8.4))
                .andExpect(jsonPath("$.content[1].diagnostics.os").value("iOS 18.1"))
                .andExpect(jsonPath("$.content[2].diagnostics").value(nullValue()));

        withDiagnostics("{\"poseModel\":\"[{x:0.1}]\"}").andExpect(status().isBadRequest());
        withDiagnostics("{\"errorId\":\"회원 이메일\"}").andExpect(status().isBadRequest());
        withDiagnostics("{\"device\":\"" + "가".repeat(61) + "\"}").andExpect(status().isBadRequest());
        withDiagnostics("{\"fps\":1000}").andExpect(status().isBadRequest());
    }

    private ResultActions withDiagnostics(String diagnostics) throws Exception {
        return call(json(post("/inquiries"), "{\"category\":\"BUG\",\"content\":\"안 돼요\",\"diagnostics\":" + diagnostics + "}"), mine);
    }

    @Test
    @DisplayName("⑦ 회원이 지워지면 문의도 지워진다")
    void deletedWithMember() throws Exception {
        send(mine, "문의");
        memberRepository.deleteById(me.getId());
        saved.remove(me);
        assertThat(inquiryRepository.count()).isZero();
    }

    private long send(String token, String content) throws Exception {
        String body = tryCreate(token, "WORKOUT", content).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.id")).longValue();
    }

    private ResultActions tryCreate(String token, String category, String text) throws Exception {
        return call(json(post("/inquiries"), "{\"category\":\"" + category + "\",\"content\":\"" + text + "\"}"), token);
    }

    private ResultActions answer(long id, String text) throws Exception {
        return call(json(put("/admin/inquiries/" + id + "/answer"), "{\"answer\":\"" + text + "\"}"), admin);
    }

    private String answeredAt() throws Exception {
        return JsonPath.read(call(get("/inquiries"), mine).andReturn().getResponse().getContentAsString(), "$[0].answeredAt");
    }

    private ResultActions read(String token, String seenUntil) throws Exception {
        return call(json(post("/inquiries/read"), "{\"seenUntil\":\"" + seenUntil + "\"}"), token);
    }

    private void unread(String token, int count) throws Exception {
        call(get("/inquiries/unread-count"), token).andExpect(status().isOk()).andExpect(content().json("{\"count\":" + count + "}"));
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
        return request.contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private ResultActions call(MockHttpServletRequestBuilder request, String token) throws Exception {
        return mockMvc.perform(request.header("Authorization", "Bearer " + token));
    }

    private String token(Member m) {
        return jwtUtil.createAccessToken(CustomUserInfoDto.builder().email(m.getEmail()).role(m.getRole()).build());
    }

    private Member save(String name, UserRole role) {
        Member m = memberRepository.saveAndFlush(Member.builder().email(name + "@example.test").username(name).password("x")
                .selectedPersona(SelectedPersona.BEGINNER).role(role).build());
        saved.add(m);
        return m;
    }
}
