package com.shadowfit.integration;

import com.shadowfit.dto.consent.ConsentItemDto;
import com.shadowfit.dto.login.CustomUserInfoDto;
import com.shadowfit.global.security.jwt.JwtUtil;
import com.shadowfit.model.appevent.AppEvent;
import com.shadowfit.model.member.ConsentType;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.repository.appevent.AppEventRepository;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.service.member.ConsentService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 앱 이벤트 받기(#1452). 단계별 수를 세는 것은 {@link AppFunnelMySqlTest}. */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@DisplayName("앱 이벤트 받기")
class AppEventIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private MemberRepository members;
    @Autowired private AppEventRepository events;
    @Autowired private ConsentService consents;
    @Autowired private MeterRegistry registry;

    private Member member;

    @BeforeEach
    void setUp() {
        member = members.saveAndFlush(Member.builder().email("ev@test.com").username("evuser").password("x").role(UserRole.USER).build());
    }

    private void agree() {
        consents.record(member.getId(), List.of(new ConsentItemDto(ConsentType.USAGE_ANALYTICS, "v1")));
    }

    private static Map<String, Object> event(String name, String value, Instant at) {
        Map<String, Object> e = new HashMap<>();
        e.put("eventId", UUID.randomUUID().toString());
        e.put("attemptId", UUID.randomUUID().toString());
        e.put("name", name);
        e.put("value", value);
        e.put("occurredAt", at.toString());
        e.put("appVersion", "1.0.0");
        return e;
    }

    private ResultActions send(List<Map<String, Object>> batch) throws Exception {
        return mockMvc.perform(post("/app-events").header("Authorization", bearer()).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("events", batch, "dropped", 0))));
    }

    private String bearer() {
        return "Bearer " + jwtUtil.createAccessToken(CustomUserInfoDto.builder().email(member.getEmail()).role(member.getRole()).build());
    }

    private double counted(String result) {
        Counter c = registry.find("shadowfit.app.events").tag("result", result).counter();
        return c == null ? 0 : c.count();
    }

    @Test
    @DisplayName("동의하지 않은 회원의 것은 204 로 답하고 저장하지 않는다")
    void withoutConsent() throws Exception {
        send(List.of(event("exercise_opened", "1", Instant.now()))).andExpect(status().isNoContent());
        assertThat(events.count()).isZero();
    }

    @Test
    @DisplayName("같은 묶음을 다시 보내거나 묶음 안에 같은 번호가 있어도 한 번만 저장한다")
    void resend() throws Exception {
        agree();
        Map<String, Object> e = event("camera_permission_result", "denied", Instant.now());
        send(List.of(e, e)).andExpect(status().isNoContent());
        send(List.of(e)).andExpect(status().isNoContent());
        assertThat(events.findAll()).singleElement().satisfies(s -> {
            assertThat(s.getChoice()).isEqualTo("denied");
            assertThat(s.getAppVersion()).isEqualTo("1.0.0");
        });
    }

    @Test
    @DisplayName("목록에 없는 이름과 값, 자유 글자는 그 건만 버리고 나머지는 저장한다")
    void invalidOnesAreDroppedAlone() throws Exception {
        agree();
        double before = counted("invalid");
        Instant now = Instant.now();
        Map<String, Object> badDetail = event("start_pressed", "1", now);
        badDetail.put("detail", "FRONT");
        Map<String, Object> badId = event("start_pressed", "1", now);
        badId.put("eventId", "me@test.com");
        Map<String, Object> badTime = event("start_pressed", "1", now);
        badTime.put("occurredAt", "어제");
        Map<String, Object> badVersion = event("start_pressed", "2", now);
        badVersion.put("appVersion", "홍길동의 앱");
        send(List.of(event("screen_text", null, now), event("health_notice_result", "키 170", now), event("exercise_opened", null, now),
                event("camera_permission_asked", "x", now), badDetail, badId, badTime, badVersion)).andExpect(status().isNoContent());
        assertThat(events.findAll()).singleElement().satisfies(s -> {
            assertThat(s.getRefId()).isEqualTo(2L);
            assertThat(s.getAppVersion()).isNull();
        });
        assertThat(counted("invalid") - before).isEqualTo(7);
    }

    @Test
    @DisplayName("휴대폰 시각이 하루 앞서면 받은 시각을 쓰고, 7일이 넘은 것은 버린다")
    void clocks() throws Exception {
        agree();
        Instant now = Instant.now();
        send(List.of(event("exercise_opened", "1", now.plus(Duration.ofDays(1))),
                event("exercise_opened", "2", now.minus(Duration.ofDays(8))),
                event("exercise_opened", "3", now.minus(Duration.ofDays(6))))).andExpect(status().isNoContent());
        List<AppEvent> saved = events.findAll();
        assertThat(saved).extracting(AppEvent::getRefId).containsExactlyInAnyOrder(1L, 3L);
        assertThat(saved).filteredOn(e -> e.getRefId() == 1L).singleElement()
                .satisfies(e -> assertThat(e.getOccurredAt()).isEqualTo(e.getReceivedAt()));
        assertThat(saved).filteredOn(e -> e.getRefId() == 3L).singleElement().satisfies(e -> assertThat(e.getOccurredAt())
                .isCloseTo(LocalDateTime.now().minusDays(6), within(1, java.time.temporal.ChronoUnit.MINUTES)));
    }

    @Test
    @DisplayName("50개를 넘는 묶음은 400")
    void tooMany() throws Exception {
        agree();
        send(IntStream.range(0, 51).mapToObj(i -> event("exercise_opened", "1", Instant.now())).toList())
                .andExpect(status().isBadRequest());
        assertThat(events.count()).isZero();
    }

    @Test
    @DisplayName("동의를 거두면 원본을 바로 지우고, 늦게 온 묶음도 저장하지 않는다. 다시 동의하면 다시 저장한다")
    void withdraw() throws Exception {
        agree();
        send(List.of(event("exercise_opened", "1", Instant.now())));
        for (int i = 0; i < 2; i++) { // 여러 번 불러도 같다
            mockMvc.perform(delete("/member/consents/usage-analytics").header("Authorization", bearer()))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.agreed.length()").value(0));
        }
        assertThat(events.count()).isZero();
        send(List.of(event("exercise_opened", "1", Instant.now()))).andExpect(status().isNoContent());
        assertThat(events.count()).isZero();
        agree();
        send(List.of(event("exercise_opened", "1", Instant.now())));
        assertThat(events.count()).isEqualTo(1);
    }
}
