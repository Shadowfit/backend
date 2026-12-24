package com.shadowfit.integration;

import com.jayway.jsonpath.JsonPath;
import com.shadowfit.dto.login.CustomUserInfoDto;
import com.shadowfit.global.security.jwt.JwtUtil;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.SelectedPersona;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.model.notice.Notice;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.repository.notice.NoticeRepository;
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
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 공지사항(문서 43) — HTTP 로 통째로. 지키는 것:
 * ① 초안은 회원에게 안 보이고, 게시하면 보이고, 내리면 다시 안 보인다 ② 고정한 것 먼저, 그다음 최근 것
 * ③ 게시 중에 고쳐도 게시 시각은 그대로, 내렸다 다시 게시하면 새 시각 ④ 일반 회원은 쓰기·관리 목록 403, 로그인 안 하면 401
 * ⑤ 잘못된 입력 400·없는 공지 404 ⑥ 고친 관리자가 누구인지 회원에게 안 나간다
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:notice;MODE=MySQL;IGNORECASE=TRUE;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "scheduling.enabled=false",
        "spring.grpc.server.enabled=false"
})
@DisplayName("공지사항 통합테스트 (문서 43)")
class NoticeIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private MemberRepository memberRepository;
    @Autowired private NoticeRepository noticeRepository;

    private final List<Member> saved = new ArrayList<>();
    private String user, admin;

    @BeforeEach
    void setUp() {
        user = token("nt-user", UserRole.USER);
        admin = token("nt-admin", UserRole.ADMIN);
    }

    @AfterEach
    void tearDown() {
        noticeRepository.deleteAll();
        memberRepository.deleteAll(saved);
        saved.clear();
    }

    @Test
    @DisplayName("①⑥ 초안 → 게시 → 내리기 → 지우기. 회원에게는 게시된 것만, 관리자 이메일 없이")
    void lifecycle() throws Exception {
        long id = create("점검 안내", false, false);
        call(get("/notices"), user).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
        call(get("/admin/notices"), admin).andExpect(jsonPath("$.content[0].publishedAt").value(nullValue()))
                .andExpect(jsonPath("$.content[0].updatedBy").value("nt-admin@example.test"));

        save(id, "점검 안내", false, true).andExpect(status().isOk());
        String body = call(get("/notices"), user).andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].content").value("내용")).andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("nt-admin").doesNotContain("updatedBy");

        save(id, "점검 안내", false, false).andExpect(status().isOk());
        call(get("/notices"), user).andExpect(jsonPath("$", hasSize(0)));
        call(delete("/admin/notices/" + id), admin).andExpect(status().isNoContent());
        call(get("/admin/notices"), admin).andExpect(jsonPath("$.totalElements").value(0));
    }

    @Test
    @DisplayName("② 고정한 것 먼저, 그다음 최근에 게시한 것부터")
    void order() throws Exception {
        LocalDateTime t = LocalDateTime.of(2026, 12, 1, 9, 0);
        noticeRepository.save(new Notice("오래된 고정", "내용", true, true, "a", t));
        noticeRepository.save(new Notice("최근", "내용", false, true, "a", t.plusDays(3)));
        noticeRepository.save(new Notice("중간", "내용", false, true, "a", t.plusDays(2)));
        call(get("/notices"), user).andExpect(jsonPath("$[*].title", contains("오래된 고정", "최근", "중간")));
    }

    @Test
    @DisplayName("③ 고쳐도 게시 시각은 그대로, 내렸다 다시 게시하면 새 시각")
    void publishedAtKept() throws Exception {
        LocalDateTime old = LocalDateTime.of(2026, 12, 1, 9, 0);
        long id = noticeRepository.save(new Notice("제목", "내용", false, true, "a", old)).getId();
        save(id, "고친 제목", true, true).andExpect(jsonPath("$.publishedAt").value("2026-12-01T09:00:00"));
        call(get("/notices"), user).andExpect(jsonPath("$[0].title").value("고친 제목"));
        save(id, "고친 제목", true, false).andExpect(status().isOk());
        save(id, "고친 제목", true, true).andExpect(status().isOk());
        assertThat(noticeRepository.findById(id).orElseThrow().getPublishedAt()).isAfter(old);
    }

    @Test
    @DisplayName("④ 일반 회원은 쓰지도 관리 목록을 보지도 못하고, 로그인하지 않으면 401")
    void authorization() throws Exception {
        long id = create("공지", false, true);
        String body = json("가짜 공지", false, true);
        call(get("/admin/notices"), user).andExpect(status().isForbidden());
        call(post("/admin/notices").contentType(MediaType.APPLICATION_JSON).content(body), user).andExpect(status().isForbidden());
        call(put("/admin/notices/" + id).contentType(MediaType.APPLICATION_JSON).content(body), user).andExpect(status().isForbidden());
        call(delete("/admin/notices/" + id), user).andExpect(status().isForbidden());
        mockMvc.perform(get("/notices")).andExpect(status().isUnauthorized());
        assertThat(noticeRepository.findAll()).extracting(Notice::getTitle).containsExactly("공지");
    }

    @Test
    @DisplayName("⑤ 빈 제목·긴 제목·빠진 값은 400, 없는 공지는 404, 너무 큰 쪽 번호도 500 이 아니다")
    void badInput() throws Exception {
        for (String bad : List.of(json("  ", false, true), json("가".repeat(101), false, true), "{\"title\":\"제목\",\"content\":\"내용\"}")) {
            call(post("/admin/notices").contentType(MediaType.APPLICATION_JSON).content(bad), admin).andExpect(status().isBadRequest());
        }
        save(999_999L, "제목", false, true).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NT001"));
        call(delete("/admin/notices/999999"), admin).andExpect(status().isNotFound());
        call(get("/admin/notices").param("page", String.valueOf(Integer.MAX_VALUE)), admin).andExpect(status().isOk());
    }

    private long create(String title, boolean pinned, boolean published) throws Exception {
        String body = call(post("/admin/notices").contentType(MediaType.APPLICATION_JSON).content(json(title, pinned, published)), admin)
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.id")).longValue();
    }

    private ResultActions save(long id, String title, boolean pinned, boolean published) throws Exception {
        return call(put("/admin/notices/" + id).contentType(MediaType.APPLICATION_JSON).content(json(title, pinned, published)), admin);
    }

    private static String json(String title, boolean pinned, boolean published) {
        return "{\"title\":\"" + title + "\",\"content\":\"내용\",\"pinned\":" + pinned + ",\"published\":" + published + "}";
    }

    private ResultActions call(MockHttpServletRequestBuilder request, String token) throws Exception {
        return mockMvc.perform(request.header("Authorization", "Bearer " + token));
    }

    private String token(String name, UserRole role) {
        Member m = memberRepository.saveAndFlush(Member.builder().email(name + "@example.test").username(name).password("x")
                .selectedPersona(SelectedPersona.BEGINNER).role(role).build());
        saved.add(m);
        return jwtUtil.createAccessToken(CustomUserInfoDto.builder().email(m.getEmail()).role(role).build());
    }
}
