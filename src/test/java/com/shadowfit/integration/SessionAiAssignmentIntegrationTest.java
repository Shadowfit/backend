package com.shadowfit.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shadowfit.dto.login.CustomUserInfoDto;
import com.shadowfit.global.security.jwt.JwtUtil;
import com.shadowfit.model.exercise.Category;
import com.shadowfit.model.exercise.Exercise;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.SelectedPersona;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.repository.exercise.CategoryRepository;
import com.shadowfit.repository.exercise.ExercisesRepository;
import com.shadowfit.repository.exercise.SessionRepository;
import com.shadowfit.repository.member.MemberRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 세션 ↔ AI 워커 배정 기록(ai-sticky-routing.md §5-2 ㄴ)을 <b>실제 DB 로</b> 확인한다.
 *
 * <p>단위 테스트({@code AiWorkerEndpointsTest}·{@code SessionServiceTest}·{@code ExerciseAnalysisServiceTest})는
 * 저장소를 목으로 대신해서 두 가지를 못 본다 — ① {@code @OptimisticLock(excluded = true)} 가 Hibernate 에서
 * 실제로 {@code version} 을 안 올리는가, ② 기록이 실제 컬럼에 들어가고 이후 응답이 그 컬럼을 따르는가.
 *
 * <p>테스트 프로파일의 AI 주소는 {@code static://localhost:0} 이라 워커 i 의 엔드포인트는 {@code localhost:i} 다.
 * {@code @Transactional} 롤백이라 afterCommit 의 실제 gRPC 발사는 일어나지 않는다
 * ({@code SessionStartResponseIntegrationTest} 와 같은 이유).
 */
@SpringBootTest(properties = "ai.channel-pool-size=3")
@AutoConfigureMockMvc
@Transactional
@DisplayName("세션 AI 워커 배정 기록 — 실제 DB")
class SessionAiAssignmentIntegrationTest {

    private static final int POOL = 3;

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private MemberRepository memberRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private ExercisesRepository exercisesRepository;
    @Autowired private SessionRepository sessionRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private EntityManager entityManager;

    private String userToken;
    private Exercise exercise;

    @BeforeEach
    void setUp() {
        Member member = memberRepository.saveAndFlush(Member.builder()
                .email("ai-assignment@test.com").username("배정테스트").password("dummy")
                .preferredUrl("https://youtu.be/dummy")
                .selectedPersona(SelectedPersona.DIET)
                .role(UserRole.USER).build());
        Category category = categoryRepository.saveAndFlush(Category.builder().name("ASSIGN_LOWER").build());
        exercise = exercisesRepository.saveAndFlush(Exercise.builder()
                .name("스쿼트").category(category).expectedDurationMinutes(15)
                .analysisSupported(true)
                .build());
        userToken = jwtUtil.createAccessToken(CustomUserInfoDto.builder()
                .email(member.getEmail()).role(member.getRole()).build());
    }

    private JsonNode startSession() throws Exception {
        String body = mockMvc.perform(post("/exercises/sessions")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"exerciseId\": " + exercise.getId() + "}"))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        // 이후 JDBC 로 보려면 영속성 컨텍스트의 INSERT·UPDATE 를 DB 로 내보내야 한다.
        entityManager.flush();
        return objectMapper.readTree(body);
    }

    @Test
    @DisplayName("세션을 시작하면 배정이 컬럼에 기록되고, 그 갱신은 version 을 올리지 않으며, 응답의 aiWorkerIndex 와 같다")
    void start_recordsAssignment_withoutBumpingVersion() throws Exception {
        JsonNode started = startSession();
        long sessionId = started.get("sessionId").asLong();
        int expectedIndex = Math.floorMod(sessionId, POOL);

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT ai_instance_endpoint, version FROM exercise_sessions WHERE id = ?", sessionId);

        assertThat(row.get("ai_instance_endpoint")).isEqualTo("localhost:" + expectedIndex);
        // INSERT 가 0 으로 넣고, 배정 UPDATE 는 @OptimisticLock(excluded) 라 그대로 0 이어야 한다.
        assertThat(((Number) row.get("version")).longValue()).isZero();
        assertThat(started.get("aiWorkerIndex").asInt()).isEqualTo(expectedIndex);
        assertThat(sessionRepository.findAiInstanceEndpointById(sessionId)).contains("localhost:" + expectedIndex);
    }

    @Test
    @DisplayName("진행 중 세션 조회는 해시가 아니라 기록을 따른다 — 기록을 다른 워커로 바꾸면 aiWorkerIndex 도 바뀐다")
    void active_followsRecord_notHash() throws Exception {
        long sessionId = startSession().get("sessionId").asLong();
        int hashed = Math.floorMod(sessionId, POOL);
        int other = (hashed + 1) % POOL;

        // 워커 수가 바뀌기 전에 시작된 세션처럼, 기록이 지금의 해시와 다른 워커를 가리키는 상황을 만든다.
        jdbcTemplate.update("UPDATE exercise_sessions SET ai_instance_endpoint = ? WHERE id = ?",
                "localhost:" + other, sessionId);
        entityManager.clear();

        mockMvc.perform(get("/sessions/active").header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessionId").value(sessionId))
                .andExpect(jsonPath("$.aiWorkerIndex").value(other));
    }

    @Test
    @DisplayName("기록이 없는 옛 세션은 예전과 같은 해시 인덱스를 받는다")
    void active_withoutRecord_fallsBackToHash() throws Exception {
        long sessionId = startSession().get("sessionId").asLong();
        jdbcTemplate.update("UPDATE exercise_sessions SET ai_instance_endpoint = NULL WHERE id = ?", sessionId);
        entityManager.clear();

        mockMvc.perform(get("/sessions/active").header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.aiWorkerIndex").value(Math.floorMod(sessionId, POOL)));
    }
}
