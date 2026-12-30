package com.shadowfit.integration;

import com.shadowfit.dto.login.CustomUserInfoDto;
import com.shadowfit.global.security.jwt.JwtUtil;
import com.shadowfit.model.exercise.Category;
import com.shadowfit.model.exercise.Exercise;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.SelectedPersona;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.repository.admin.AdminChangeRepository;
import com.shadowfit.repository.exercise.CategoryRepository;
import com.shadowfit.repository.exercise.ExercisesRepository;
import com.shadowfit.repository.member.MemberRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 관리자가 바꾼 판정 설정이 누가·무엇에서 무엇으로 남고, 이유를 나중에 적을 수 있는지 (#1474). */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = {"scheduling.enabled=false"})
@DisplayName("관리자 설정 변경 이력 (#1474)")
class AdminChangeIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private MemberRepository memberRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private ExercisesRepository exercisesRepository;
    @Autowired private AdminChangeRepository adminChangeRepository;

    private String admin, user;
    private Long exerciseId;

    @BeforeEach
    void setUp() {
        admin = token("change-admin", UserRole.ADMIN);
        user = token("change-user", UserRole.USER);
        Category category = categoryRepository.save(Category.builder().name("CHANGE").build());
        exerciseId = exercisesRepository.saveAndFlush(Exercise.builder().name("시험 스쿼트").code("CHANGE_SQUAT").category(category)
                .expectedDurationMinutes(10).analysisSupported(true).build()).getId();
    }

    @Test
    @DisplayName("기준을 바꾸고 분석을 끄면 최근 것부터 남는다. 같은 값으로 저장하면 안 남는다. 로그에는 이메일이 없다")
    void records(CapturedOutput output) throws Exception {
        thresholds(85, 60).andExpect(status().isOk());
        thresholds(85, 60).andExpect(status().isOk());
        thresholds(50, 60).andExpect(status().isBadRequest());
        send(patch("/admin/exercises/" + exerciseId + "/analysis-support"), "{\"supported\":false}", admin).andExpect(status().isOk());

        send(get("/admin/changes"), null, admin).andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.content[0].summary").value("시험 스쿼트 AI 분석 켬 → 끔"))
                .andExpect(jsonPath("$.content[1].summary").value("시험 스쿼트 판정 기준(정석/위험) 80/60 → 85/60"))
                .andExpect(jsonPath("$.content[1].changedBy").value("change-admin@example.test"))
                .andExpect(jsonPath("$.content[1].reason").value(nullValue()));
        // 알람 람다가 이 모양으로 로그에서 찾는다
        assertThat(output.getOut()).containsPattern("관리자 설정 변경 #\\d+: 시험 스쿼트 AI 분석 켬 → 끔");
        assertThat(output.getOut().lines().filter(l -> l.contains("관리자 설정 변경"))).noneMatch(l -> l.contains("@example.test"));
    }

    @Test
    @DisplayName("이유는 나중에 적는다. 일반 회원 403, 빈 이유 400, 없는 기록 404")
    void reason() throws Exception {
        thresholds(85, 60);
        Long id = adminChangeRepository.findAll().getFirst().getId();
        send(put("/admin/changes/" + id + "/reason"), "{\"reason\":\" 신고가 몰려서 \"}", admin).andExpect(status().isNoContent());
        send(get("/admin/changes"), null, admin).andExpect(jsonPath("$.content[0].reason").value("신고가 몰려서"));
        send(put("/admin/changes/" + id + "/reason"), "{\"reason\":\" \"}", admin).andExpect(status().isBadRequest());
        send(put("/admin/changes/999999/reason"), "{\"reason\":\"이유\"}", admin).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("AC001"));
        send(get("/admin/changes"), null, user).andExpect(status().isForbidden());
        send(put("/admin/changes/" + id + "/reason"), "{\"reason\":\"이유\"}", user).andExpect(status().isForbidden());
    }

    private ResultActions thresholds(int good, int warn) throws Exception {
        return send(patch("/admin/exercises/" + exerciseId + "/thresholds"), "{\"good\":" + good + ",\"warn\":" + warn + "}", admin);
    }

    private ResultActions send(MockHttpServletRequestBuilder request, String body, String token) throws Exception {
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mockMvc.perform(request.header("Authorization", "Bearer " + token));
    }

    private String token(String name, UserRole role) {
        Member m = memberRepository.saveAndFlush(Member.builder().email(name + "@example.test").username(name).password("x")
                .selectedPersona(SelectedPersona.BEGINNER).role(role).build());
        return jwtUtil.createAccessToken(CustomUserInfoDto.builder().email(m.getEmail()).role(m.getRole()).build());
    }
}
