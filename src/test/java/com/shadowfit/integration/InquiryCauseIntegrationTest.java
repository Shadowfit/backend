package com.shadowfit.integration;

import com.shadowfit.dto.inquiry.InquiryCauseStatsDto;
import com.shadowfit.dto.inquiry.InquiryCauseStatsDto.CauseRow;
import com.shadowfit.dto.inquiry.InquiryCauseStatsDto.IssueRow;
import com.shadowfit.dto.login.CustomUserInfoDto;
import com.shadowfit.global.security.jwt.JwtUtil;
import com.shadowfit.model.inquiry.InquiryCause;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.SelectedPersona;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.service.inquiry.InquiryService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 문의의 원인·이슈·걸린 시간(#1472). 가짜 문의 30개로 원인별 수와 시간이 나오는지 본다. */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = {"scheduling.enabled=false"})
@DisplayName("문의 원인과 걸린 시간 (#1472)")
class InquiryCauseIntegrationTest {

    private static final YearMonth MONTH = YearMonth.of(2026, 11);

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private EntityManager entityManager;
    @Autowired private MemberRepository memberRepository;
    @Autowired private InquiryService inquiryService;

    private Member member;
    private String user, admin;

    @BeforeEach
    void setUp() {
        member = save("cause-member", UserRole.USER);
        user = token(member);
        admin = token(save("cause-admin", UserRole.ADMIN));
    }

    @Test
    @DisplayName("가짜 문의 30개 — 온 달로 묶어 원인별 수, 첫 답변·해결까지의 중앙값, 이어진 이슈를 센다")
    void thirtyInquiries() {
        LocalDateTime start = MONTH.atDay(1).atStartOfDay();
        for (int i = 0; i < 12; i++) insert(start.plusHours(i), "USAGE", null, 10 + i, 10 + i);
        for (int i = 0; i < 8; i++) insert(start.plusDays(1).plusHours(i), "BUG", i < 5 ? 101 : 102, 60, i < 3 ? 3000 : null);
        for (int i = 0; i < 5; i++) insert(start.plusDays(2).plusHours(i), "REQUEST", 101, 100, 100);
        for (int i = 0; i < 3; i++) insert(start.plusDays(3).plusHours(i), "ACCOUNT", null, 30, 30);
        insert(MONTH.atEndOfMonth().atTime(23, 59, 59), "UNKNOWN", null, 5, null);
        insert(start.plusDays(4), null, null, null, null);
        insert(start.minusSeconds(1), "BUG", 999, 1, 1);          // 지난달
        insert(start.plusMonths(1), "BUG", 999, 1, 1);            // 다음 달

        InquiryCauseStatsDto stats = inquiryService.causes(MONTH);

        assertThat(stats.total()).isEqualTo(30);
        assertThat(stats.causes()).containsExactly(
                new CauseRow(InquiryCause.USAGE, 12, 0, 15L, 15L),
                new CauseRow(InquiryCause.BUG, 8, 5, 60L, 3000L),
                new CauseRow(InquiryCause.REQUEST, 5, 0, 100L, 100L),
                new CauseRow(InquiryCause.ACCOUNT, 3, 0, 30L, 30L),
                new CauseRow(InquiryCause.UNKNOWN, 1, 1, 5L, null),
                new CauseRow(null, 1, 1, null, null));
        assertThat(stats.issues()).containsExactly(new IssueRow(101, 10), new IssueRow(102, 3));
    }

    @Test
    @DisplayName("답을 고쳐도 첫 답변 시각은 남고, 원인만 바꾸면 회원에게 «답변 도착» 이 다시 뜨지 않는다")
    void triage() throws Exception {
        long id = insert(LocalDateTime.now().minusHours(3).withNano(0), null, null, null, null);
        send(put("/admin/inquiries/" + id + "/answer"), "{\"answer\":\"고치는 중이에요\",\"triage\":{\"cause\":\"BUG\",\"issueNumber\":77,\"resolved\":false}}", admin)
                .andExpect(status().isNoContent());
        Map<String, Object> first = row(id);
        assertThat(first).containsEntry("CAUSE", "BUG").containsEntry("ISSUE_NUMBER", 77).containsEntry("RESOLVED_AT", null);
        assertThat(first.get("FIRST_ANSWERED_AT")).isNotNull();

        jdbc.update("UPDATE inquiries SET first_answered_at = ?, answer_read_at = ? WHERE id = ?",
                LocalDateTime.now().minusHours(2).withNano(0), LocalDateTime.now().withNano(0), id);
        Object firstAnswered = row(id).get("FIRST_ANSWERED_AT");
        send(put("/admin/inquiries/" + id + "/triage"), "{\"cause\":\"BUG\",\"issueNumber\":77,\"resolved\":true}", admin).andExpect(status().isNoContent());
        Map<String, Object> resolved = row(id);
        assertThat(resolved.get("RESOLVED_AT")).isNotNull();
        assertThat(resolved.get("ANSWER_READ_AT")).isNotNull();

        send(put("/admin/inquiries/" + id + "/answer"), "{\"answer\":\"고친 답\"}", admin).andExpect(status().isNoContent());
        assertThat(row(id)).containsEntry("FIRST_ANSWERED_AT", firstAnswered).containsEntry("CAUSE", "BUG");
        send(get("/admin/inquiries").param("status", "ANSWERED"), null, admin)
                .andExpect(jsonPath("$.content[0].cause").value("BUG"))
                .andExpect(jsonPath("$.content[0].issueNumber").value(77))
                .andExpect(jsonPath("$.content[0].resolved").value(true));
    }

    @Test
    @DisplayName("회원 응답에는 원인이 없고, 일반 회원은 403, 잘못된 값은 400, 없는 문의는 404")
    void guards() throws Exception {
        long id = insert(LocalDateTime.now().withNano(0), "BUG", 77, 1, null);
        String mine = send(get("/inquiries"), null, user).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(mine).doesNotContain("cause").doesNotContain("issueNumber").doesNotContain("resolved");
        String ok = "{\"cause\":\"BUG\",\"resolved\":false}";
        send(put("/admin/inquiries/" + id + "/triage"), ok, user).andExpect(status().isForbidden());
        send(get("/admin/inquiries/causes"), null, user).andExpect(status().isForbidden());
        send(put("/admin/inquiries/" + id + "/triage"), "{\"resolved\":true}", admin).andExpect(status().isBadRequest());
        send(put("/admin/inquiries/" + id + "/triage"), "{\"cause\":\"BUG\",\"issueNumber\":0,\"resolved\":true}", admin).andExpect(status().isBadRequest());
        send(put("/admin/inquiries/" + id + "/answer"), "{\"answer\":\"답\",\"triage\":{\"resolved\":true}}", admin).andExpect(status().isBadRequest());
        send(put("/admin/inquiries/999999/triage"), ok, admin).andExpect(status().isNotFound());
        send(get("/admin/inquiries/causes").param("month", "2026-13"), null, admin).andExpect(status().isBadRequest());
        send(get("/admin/inquiries/causes"), null, admin).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1));
    }

    private long insert(LocalDateTime created, String cause, Integer issue, Integer firstAnswerMinutes, Integer resolveMinutes) {
        LocalDateTime answered = firstAnswerMinutes == null ? null : created.plusMinutes(firstAnswerMinutes);
        jdbc.update("INSERT INTO inquiries (member_id, category, content, created_at, answer, answered_at, first_answered_at, cause, issue_number, resolved_at) "
                        + "VALUES (?, 'OTHER', '가짜 문의', ?, ?, ?, ?, ?, ?, ?)",
                member.getId(), created, answered == null ? null : "답", answered, answered, cause, issue,
                resolveMinutes == null ? null : created.plusMinutes(resolveMinutes));
        return jdbc.queryForObject("SELECT MAX(id) FROM inquiries", Long.class);
    }

    private Map<String, Object> row(long id) {
        entityManager.flush();
        entityManager.clear(); // 시험이 DB 를 직접 고치므로 JPA 가 들고 있던 옛 값으로 덮어쓰지 않게 비운다
        return jdbc.queryForMap("SELECT * FROM inquiries WHERE id = ?", id);
    }

    private ResultActions send(MockHttpServletRequestBuilder request, String body, String token) throws Exception {
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mockMvc.perform(request.header("Authorization", "Bearer " + token));
    }

    private String token(Member m) {
        return jwtUtil.createAccessToken(CustomUserInfoDto.builder().email(m.getEmail()).role(m.getRole()).build());
    }

    private Member save(String name, UserRole role) {
        return memberRepository.saveAndFlush(Member.builder().email(name + "@example.test").username(name).password("x")
                .selectedPersona(SelectedPersona.BEGINNER).role(role).build());
    }
}
