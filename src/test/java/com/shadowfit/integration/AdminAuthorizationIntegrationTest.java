package com.shadowfit.integration;

import tools.jackson.databind.ObjectMapper;
import com.shadowfit.dto.admin.ThresholdUpdateDto;
import com.shadowfit.dto.login.CustomUserInfoDto;
import com.shadowfit.global.security.jwt.JwtUtil;
import com.shadowfit.model.exercise.Exercise;
import com.shadowfit.model.exercise.Category;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.repository.exercise.ExercisesRepository;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.service.exercise.ExerciseAnalysisService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doNothing;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * @PreAuthorize("hasRole('ADMIN')") 경계 통합테스트 — AdminExerciseController,
 * ExercisesController.extractReference 둘 다 지금까지 이 권한 경계가 실제로 작동하는지
 * 검증한 적이 한 번도 없었음. USER 역할로 호출 시 진짜로 막히는지가 핵심.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@Import(AdminAuthorizationIntegrationTest.UnguardedAdminController.class)
@DisplayName("관리자 권한(@PreAuthorize·경로 규칙) 통합테스트")
class AdminAuthorizationIntegrationTest {

    /** {@code @PreAuthorize} 를 빠뜨린 관리자 컨트롤러 — SecurityConfig 의 경로 규칙만 남은 상태를 만든다. */
    @RestController
    static class UnguardedAdminController {
        @GetMapping("/admin/test-unguarded")
        String unguarded() {
            return "ok";
        }
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private MemberRepository memberRepository;
    @Autowired private ExercisesRepository exercisesRepository;
    @Autowired private com.shadowfit.repository.exercise.CategoryRepository categoryRepository;
    @MockitoBean private ExerciseAnalysisService analysisService; // 실제 gRPC/추출 로직 우회, 권한만 검증

    private Exercise exercise;
    private String userToken;
    private String adminToken;

    @BeforeEach
    void setUp() {
        Member user = memberRepository.saveAndFlush(Member.builder()
                .email("user@test.com").username("u").password("dummy").role(UserRole.USER).build());
        Member admin = memberRepository.saveAndFlush(Member.builder()
                .email("admin@test.com").username("a").password("dummy").role(UserRole.ADMIN).build());
        Category category = categoryRepository.save(Category.builder().name("LOWER").build());
        exercise = exercisesRepository.saveAndFlush(Exercise.builder()
                .name("스쿼트").category(category).expectedDurationMinutes(15)
                .build());

        userToken = jwtUtil.createAccessToken(CustomUserInfoDto.builder().email(user.getEmail()).role(user.getRole()).build());
        adminToken = jwtUtil.createAccessToken(CustomUserInfoDto.builder().email(admin.getEmail()).role(admin.getRole()).build());
    }

    @Test
    @DisplayName("@PreAuthorize 를 빠뜨린 /admin 경로 — 비로그인 401, USER 403, ADMIN 200")
    void unguardedAdminPath_isBlockedByPathRule() throws Exception {
        mockMvc.perform(get("/admin/test-unguarded")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/admin/test-unguarded").header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("A002"));
        mockMvc.perform(get("/admin/test-unguarded").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("임계값 변경 — USER 역할이면 403")
    void updateThresholds_userRole_returns403() throws Exception {
        ThresholdUpdateDto dto = new ThresholdUpdateDto(new BigDecimal("80"), new BigDecimal("60"));

        mockMvc.perform(patch("/admin/exercises/" + exercise.getId() + "/thresholds")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(dto)))
                .andExpect(status().isForbidden())
                // @PreAuthorize 403(MVC 안)도 필터체인 403 과 같은 code 여야 한다 — CustomAccessDeniedHandlerTest 와 짝
                .andExpect(jsonPath("$.code").value("A002"));
    }

    @Test
    @DisplayName("임계값 변경 — ADMIN 역할이면 200")
    void updateThresholds_adminRole_returns200() throws Exception {
        ThresholdUpdateDto dto = new ThresholdUpdateDto(new BigDecimal("80"), new BigDecimal("60"));

        mockMvc.perform(patch("/admin/exercises/" + exercise.getId() + "/thresholds")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(dto)))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("기준 좌표 추출 — USER 역할이면 403")
    void extractReference_userRole_returns403() throws Exception {
        mockMvc.perform(post("/exercises/" + exercise.getId() + "/reference")
                        .header("Authorization", "Bearer " + userToken)
                        .param("youtubeUrl", "https://youtu.be/dummy"))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("기준 좌표 추출 — ADMIN 역할이면 통과(202). 값은 파일 경로다 (URL 은 아래 400)")
    void extractReference_adminRole_returns202() throws Exception {
        doNothing().when(analysisService).extractReferencePoses(anyLong(), anyString());

        mockMvc.perform(post("/exercises/" + exercise.getId() + "/reference")
                        .header("Authorization", "Bearer " + adminToken)
                        .param("youtubeUrl", "/data/reference-videos/1/dummy.mp4"))
                .andExpect(status().isAccepted());
    }

    @Test
    @DisplayName("기준 좌표 추출 — http(s) URL 이면 202 가 아니라 400 W023, AI 호출도 안 한다 (#800)")
    void extractReference_httpUrl_returns400() throws Exception {
        for (String url : new String[]{"https://youtu.be/dummy", "http://example.com/a.mp4",
                "HTTPS://YOUTU.BE/DUMMY", "  https://youtu.be/dummy"}) {
            mockMvc.perform(post("/exercises/" + exercise.getId() + "/reference")
                            .header("Authorization", "Bearer " + adminToken)
                            .param("youtubeUrl", url))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("W023"));
        }
        org.mockito.Mockito.verify(analysisService, org.mockito.Mockito.never())
                .extractReferencePoses(anyLong(), anyString());
    }

    @Test
    @DisplayName("전송 실패 목록·재전송(문서 38 D2) — USER 는 403, ADMIN 은 목록 200·없는 id 재전송 404")
    void outboxFailed_adminOnly() throws Exception {
        mockMvc.perform(get("/admin/outbox/failed").header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/admin/outbox/1/requeue").header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/admin/outbox/failed").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isArray());
        mockMvc.perform(post("/admin/outbox/999999/requeue").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("OB001"));
    }
}
