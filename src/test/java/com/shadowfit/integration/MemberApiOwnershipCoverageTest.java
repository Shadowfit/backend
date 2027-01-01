package com.shadowfit.integration;

import com.jayway.jsonpath.JsonPath;
import com.shadowfit.dto.login.CustomUserInfoDto;
import com.shadowfit.global.security.jwt.JwtUtil;
import com.shadowfit.model.exercise.Category;
import com.shadowfit.model.exercise.Exercise;
import com.shadowfit.model.exercise.Session;
import com.shadowfit.model.exercise.Status;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.SelectedPersona;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.repository.exercise.CategoryRepository;
import com.shadowfit.repository.exercise.ExercisesRepository;
import com.shadowfit.repository.exercise.SessionRepository;
import com.shadowfit.repository.member.MemberRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * 회원용 API 전부에 «누가 쓸 수 있나» 를 적고, 주인이 있는 자원은 남이 불러 본다(#1396).
 * 관리자 API 는 {@link AdminApiCoverageTest} 가 본다.
 *
 * <p>새 API 를 만들면 {@link #ACCESS} 에 적기 전까지 실패한다. 주인이 있다고 적으면 {@link #probes()} 에
 * 남이 부르는 요청을 더하기 전까지 또 실패한다. 응답 코드 기준은
 * {@code docs/decisions/resource-ownership-403-vs-404.md}(개인 소유 404, 그룹 403).
 *
 * <p>여기서 보지 않는 것: 웹소켓 구독, AI 서버가 직접 받는 요청, 서명 주소(사진)의 만료.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@DisplayName("남의 자원에는 닿지 못한다")
class MemberApiOwnershipCoverageTest {

    private enum Access {
        /** 로그인 없이, 또는 누구나 같은 답. */
        PUBLIC,
        /** 대상이 토큰의 주인뿐이다. 남의 것을 가리킬 방법이 없다. */
        SELF,
        /** 개인 소유 자원을 id 로 가리킨다. 남의 것은 404. */
        OWNER,
        /** 모임 자원. 멤버가 아니면 403. */
        GROUP,
        /** 신고 대상을 id 로 가리킨다. 볼 수 없는 대상은 404. */
        VISIBLE_TARGET,
        /** 다른 회원이 대상인 것이 기능이다. 관계 검사는 그 기능의 시험이 본다. */
        OTHER_MEMBER,
        /** 경로의 이메일이 본인이어야 한다. 403. */
        SELF_EMAIL,
        /** 담당 트레이너만. 403. */
        TRAINER,
        /** 관리자만. {@link AdminApiCoverageTest} 가 본다. */
        ADMIN
    }

    private static final Set<Access> NEEDS_PROBE =
            Set.of(Access.OWNER, Access.GROUP, Access.VISIBLE_TARGET, Access.SELF_EMAIL, Access.TRAINER);

    private static final Map<String, Access> ACCESS = new LinkedHashMap<>();

    private static void allow(Access access, String... endpoints) {
        for (String endpoint : endpoints) {
            ACCESS.put(endpoint, access);
        }
    }

    static {
        allow(Access.PUBLIC,
                "GET /health", "GET /notices", "GET /exercises", "GET /feed-photos/{name}",
                "POST /member/login", "POST /member/signup", "POST /member/reissue",
                "POST /member/password/reset-request", "POST /member/password/reset",
                "POST /member/oauth/login", "POST /member/oauth/signup", "POST /member/oauth/link");
        allow(Access.SELF,
                "POST /member/logout", "GET /member/consents", "POST /member/consents", "DELETE /member/consents/health-info",
                "DELETE /member/consents/usage-analytics", "POST /app-events",
                "GET /attendance/mine",
                "GET /reports/weekly-summary", "GET /reports/weekly-report", "GET /reports/calendar",
                "GET /reports/daily", "POST /reports/daily-logs",
                "POST /exercises/sessions", "GET /sessions/active",
                "GET /exercises/{exerciseId}/feedback-templates",
                "GET /friends", "GET /friends/nudged-today",
                "POST /goals", "GET /goals",
                "POST /groups", "POST /groups/join", "GET /groups/mine", "GET /invitations/mine",
                "POST /inquiries", "GET /inquiries", "GET /inquiries/unread-count", "POST /inquiries/read",
                "GET /blocks", "GET /record-questions", "POST /record-questions",
                "GET /notifications", "GET /notifications/unread-count",
                "GET /patterns/periodicity", "GET /patterns/intensity-trend", "GET /patterns/consistency",
                "GET /preferences/tts", "PATCH /preferences/tts",
                "POST /push-tokens", "GET /recommendations/next-session");
        allow(Access.OWNER,
                "GET /reports/session/{sessionId}",
                "GET /reports/session/{sessionId}/verdict-reports",
                "POST /reports/session/{sessionId}/verdict-reports",
                "POST /sessions/{sessionId}/reattach", "PATCH /sessions/{sessionId}/end",
                "DELETE /sessions/{sessionId}",
                "GET /sessions/{sessionId}/feedbacks", "GET /sessions/{sessionId}/feedback-summary",
                "GET /groups/shares",
                "PATCH /goals/{goalId}", "DELETE /goals/{goalId}",
                "PATCH /notifications/{notificationId}/read",
                "POST /invitations/{invitationId}/accept", "POST /invitations/{invitationId}/decline");
        allow(Access.GROUP,
                "GET /groups/{groupId}", "GET /groups/{groupId}/members/status",
                "GET /groups/{groupId}/attendance", "POST /groups/{groupId}/invite-code",
                "PUT /groups/{groupId}/owner", "DELETE /groups/{groupId}/members/me",
                "GET /groups/{groupId}/events", "GET /groups/{groupId}/feed",
                "PUT /groups/{groupId}/events/{seq}/reactions/{kind}",
                "DELETE /groups/{groupId}/events/{seq}/reactions/{kind}",
                "PUT /groups/{groupId}/events/{seq}/cheers", "DELETE /groups/{groupId}/events/{seq}/cheers",
                "POST /groups/{groupId}/shares", "POST /groups/{groupId}/invitations");
        allow(Access.VISIBLE_TARGET, "POST /reports");
        allow(Access.OTHER_MEMBER,
                "POST /friends/{memberId}/nudge", "POST /friends/{memberId}/cheer",
                "POST /blocks/{memberId}", "DELETE /blocks/{memberId}");
        allow(Access.SELF_EMAIL,
                "DELETE /member/{email}", "GET /member/onboarding/{email}", "PATCH /member/onboarding/{email}");
        allow(Access.TRAINER, "GET /coaching/trainer/{userId}/stream");
        allow(Access.ADMIN, "POST /exercises/{exerciseId}/reference");
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private MemberRepository memberRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private ExercisesRepository exercisesRepository;
    @Autowired private SessionRepository sessionRepository;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping handlerMapping;

    private Member owner, invitee, stranger;
    private String ownerToken, inviteeToken, strangerToken;
    private Session running, finished;
    private long goalId, notificationId, groupId, invitationId, eventId, seq;
    private String inviteCode;

    @BeforeEach
    void setUp() throws Exception {
        owner = member("owner");
        invitee = member("invitee");
        stranger = member("stranger");
        ownerToken = token(owner);
        inviteeToken = token(invitee);
        strangerToken = token(stranger);

        Category category = categoryRepository.save(Category.builder().name("LOWER").build());
        Exercise squat = exercisesRepository.saveAndFlush(Exercise.builder()
                .name("스쿼트").category(category).expectedDurationMinutes(15).build());
        running = session(squat, Status.IN_PROGRESS, null);
        finished = session(squat, Status.COMPLETED, LocalDateTime.now().minusMinutes(1));

        goalId = id(send(ownerToken, "POST", "/goals", "{\"goalType\":\"WEEKLY_SESSIONS\",\"targetValue\":3}"), "$.id");

        String group = send(ownerToken, "POST", "/groups", "{\"name\":\"아침반\"}");
        groupId = id(group, "$.id");
        inviteCode = jdbcTemplate.queryForObject("SELECT invite_code FROM workout_groups WHERE id = ?", String.class, groupId);
        invitationId = id(send(ownerToken, "POST", "/groups/" + groupId + "/invitations",
                "{\"inviteeId\":" + invitee.getId() + "}"), "$.id");

        send(ownerToken, multipart("/groups/{g}/shares", groupId).param("sessionId", finished.getId().toString()));
        Map<String, Object> event = jdbcTemplate.queryForMap(
                "SELECT id, seq FROM group_events WHERE group_id = ? ORDER BY seq DESC LIMIT 1", groupId);
        eventId = ((Number) event.get("id")).longValue();
        seq = ((Number) event.get("seq")).longValue();

        jdbcTemplate.update("INSERT INTO notifications (sender_id, recipient_id, type, target_date, created_at) "
                + "VALUES (?, ?, 'NUDGE', CURRENT_DATE, CURRENT_TIMESTAMP)", invitee.getId(), owner.getId());
        notificationId = jdbcTemplate.queryForObject(
                "SELECT MAX(id) FROM notifications WHERE recipient_id = ?", Long.class, owner.getId());
    }

    @Test
    @DisplayName("회원용 API 는 모두 «누가 쓸 수 있나» 표에 있다")
    void everyEndpoint_isListed() {
        Set<String> registered = new TreeSet<>();
        handlerMapping.getHandlerMethods().forEach((info, handler) -> {
            if (!handler.getBeanType().getPackageName().startsWith("com.shadowfit")) {
                return;
            }
            for (String path : info.getPatternValues()) {
                // /internal 은 회원이 아니라 AI 서버가 내부 토큰으로 부른다 — AiCallbackControllerTest 가 본다.
                if (path.equals("/admin") || path.startsWith("/admin/") || path.startsWith("/internal/")) {
                    continue;
                }
                info.getMethodsCondition().getMethods().forEach(m -> registered.add(m.name() + " " + path));
            }
        });

        assertThat(registered).as("ACCESS 에 없는 API 는 누가 쓸 수 있는지 적는다. 없어진 API 는 지운다")
                .containsExactlyInAnyOrderElementsOf(ACCESS.keySet());
    }

    @Test
    @DisplayName("주인이 있는 API 는 남이 부르는 요청이 하나씩 있다")
    void everyOwnedEndpoint_hasProbe() {
        Set<String> owned = ACCESS.entrySet().stream()
                .filter(e -> NEEDS_PROBE.contains(e.getValue()))
                .map(Map.Entry::getKey)
                .collect(Collectors.toCollection(TreeSet::new));

        assertThat(probes().keySet()).as("probes() 에 빠진 API 를 더한다").containsExactlyInAnyOrderElementsOf(owned);
    }

    @Test
    @DisplayName("남이 부르면 정한 코드로 거절하고, 주인의 자원은 그대로다")
    void stranger_isRejected_andNothingChanges() throws Exception {
        List<String> open = new ArrayList<>();
        for (Map.Entry<String, Supplier<AbstractMockHttpServletRequestBuilder<?>>> probe : probes().entrySet()) {
            int expected = switch (ACCESS.get(probe.getKey())) {
                case OWNER, VISIBLE_TARGET -> 404;
                default -> 403;
            };
            var response = mockMvc.perform(probe.getValue().get()
                    .header("Authorization", "Bearer " + strangerToken)).andReturn().getResponse();
            if (response.getStatus() != expected) {
                open.add(probe.getKey() + " → " + response.getStatus() + " " + response.getContentAsString());
            }
        }

        assertThat(open).as("남에게 정한 코드와 다르게 답한 API").isEmpty();
        assertOwnerDataUntouched();
    }

    @Test
    @DisplayName("남의 모임에 내 세션은 올릴 수 없고, 내 모임에 남의 세션도 올릴 수 없다")
    void share_checksBothGroupAndSession() throws Exception {
        long strangersGroup = id(send(strangerToken, "POST", "/groups", "{\"name\":\"저녁반\"}"), "$.id");

        int status = mockMvc.perform(multipart("/groups/{g}/shares", strangersGroup)
                        .param("sessionId", finished.getId().toString())
                        .header("Authorization", "Bearer " + strangerToken))
                .andReturn().getResponse().getStatus();

        assertThat(status).isEqualTo(404);
        assertThat(count("SELECT COUNT(*) FROM group_events WHERE group_id = ? AND source_id = ?",
                strangersGroup, finished.getId())).isZero();
    }

    @Test
    @DisplayName("모임을 나간 사람은 그 모임의 API 를 더 쓰지 못한다")
    void formerMember_losesGroupAccess() throws Exception {
        send(inviteeToken, "POST", "/groups/join", "{\"inviteCode\":\"" + inviteCode + "\"}");
        send(inviteeToken, "DELETE", "/groups/" + groupId + "/members/me", null);

        List<String> open = new ArrayList<>();
        for (Map.Entry<String, Supplier<AbstractMockHttpServletRequestBuilder<?>>> probe : probes().entrySet()) {
            if (ACCESS.get(probe.getKey()) != Access.GROUP) {
                continue;
            }
            int status = mockMvc.perform(probe.getValue().get()
                    .header("Authorization", "Bearer " + inviteeToken)).andReturn().getResponse().getStatus();
            if (status != 403) {
                open.add(probe.getKey() + " → " + status);
            }
        }

        assertThat(open).as("나간 사람에게 열려 있는 모임 API").isEmpty();
    }

    private Map<String, Supplier<AbstractMockHttpServletRequestBuilder<?>>> probes() {
        Map<String, Supplier<AbstractMockHttpServletRequestBuilder<?>>> probes = new LinkedHashMap<>();
        probe(probes, "GET /reports/session/{sessionId}", () -> finished.getId(), null);
        probe(probes, "GET /reports/session/{sessionId}/verdict-reports", () -> finished.getId(), null);
        probe(probes, "POST /reports/session/{sessionId}/verdict-reports", () -> finished.getId(),
                "{\"counted\":true,\"repNo\":1,\"reason\":\"NOT_A_REP\"}");
        probe(probes, "POST /sessions/{sessionId}/reattach", () -> running.getId(), null);
        probe(probes, "PATCH /sessions/{sessionId}/end", () -> running.getId(), null);
        probe(probes, "DELETE /sessions/{sessionId}", () -> finished.getId(), null);
        probe(probes, "GET /sessions/{sessionId}/feedbacks", () -> finished.getId(), null);
        probe(probes, "GET /sessions/{sessionId}/feedback-summary", () -> finished.getId(), null);
        probes.put("GET /groups/shares",
                () -> request(HttpMethod.GET, "/groups/shares").param("sessionId", finished.getId().toString()));
        probe(probes, "PATCH /goals/{goalId}", () -> goalId, "{\"targetValue\":7}");
        probe(probes, "DELETE /goals/{goalId}", () -> goalId, null);
        probe(probes, "PATCH /notifications/{notificationId}/read", () -> notificationId, null);
        probe(probes, "POST /invitations/{invitationId}/accept", () -> invitationId, null);
        probe(probes, "POST /invitations/{invitationId}/decline", () -> invitationId, null);

        probe(probes, "GET /groups/{groupId}", () -> groupId, null);
        probe(probes, "GET /groups/{groupId}/members/status", () -> groupId, null);
        probes.put("GET /groups/{groupId}/attendance",
                () -> request(HttpMethod.GET, "/groups/{g}/attendance", groupId).param("year", "2026").param("month", "12"));
        probe(probes, "POST /groups/{groupId}/invite-code", () -> groupId, null);
        probes.put("PUT /groups/{groupId}/owner", () -> json("PUT", "{\"memberId\":" + owner.getId() + "}",
                "/groups/{g}/owner", groupId));
        probe(probes, "DELETE /groups/{groupId}/members/me", () -> groupId, null);
        probe(probes, "GET /groups/{groupId}/events", () -> groupId, null);
        probe(probes, "GET /groups/{groupId}/feed", () -> groupId, null);
        probes.put("PUT /groups/{groupId}/events/{seq}/reactions/{kind}",
                () -> request(HttpMethod.PUT, "/groups/{g}/events/{s}/reactions/FIRE", groupId, seq));
        probes.put("DELETE /groups/{groupId}/events/{seq}/reactions/{kind}",
                () -> request(HttpMethod.DELETE, "/groups/{g}/events/{s}/reactions/FIRE", groupId, seq));
        probes.put("PUT /groups/{groupId}/events/{seq}/cheers",
                () -> json("PUT", "{\"message\":\"힘내\"}", "/groups/{g}/events/{s}/cheers", groupId, seq));
        probes.put("DELETE /groups/{groupId}/events/{seq}/cheers",
                () -> request(HttpMethod.DELETE, "/groups/{g}/events/{s}/cheers", groupId, seq));
        probes.put("POST /groups/{groupId}/shares",
                () -> multipart("/groups/{g}/shares", groupId).param("sessionId", finished.getId().toString()));
        probes.put("POST /groups/{groupId}/invitations", () -> json("POST", "{\"inviteeId\":" + stranger.getId() + "}",
                "/groups/{g}/invitations", groupId));

        probes.put("POST /reports", () -> json("POST",
                "{\"targetType\":\"FEED_POST\",\"targetId\":" + eventId + ",\"reason\":\"SPAM\"}", "/reports"));

        probes.put("DELETE /member/{email}",
                () -> request(HttpMethod.DELETE, "/member/{e}", owner.getEmail()));
        probes.put("GET /member/onboarding/{email}",
                () -> request(HttpMethod.GET, "/member/onboarding/{e}", owner.getEmail()));
        probes.put("PATCH /member/onboarding/{email}",
                () -> json("PATCH", "{\"height\":100}", "/member/onboarding/{e}", owner.getEmail()));
        probes.put("GET /coaching/trainer/{userId}/stream",
                () -> request(HttpMethod.GET, "/coaching/trainer/{u}/stream", owner.getId()));
        return probes;
    }

    /** 경로 변수가 하나인 «METHOD /path/{id}» 요청. id 는 부를 때 읽는다. */
    private static void probe(Map<String, Supplier<AbstractMockHttpServletRequestBuilder<?>>> probes, String endpoint,
                              Supplier<Long> id, String body) {
        String[] parts = endpoint.split(" ", 2);
        probes.put(endpoint, () -> body == null
                ? request(HttpMethod.valueOf(parts[0]), parts[1], id.get())
                : json(parts[0], body, parts[1], id.get()));
    }

    private static MockHttpServletRequestBuilder json(String method, String body, String path, Object... vars) {
        return request(HttpMethod.valueOf(method), path, vars).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private void assertOwnerDataUntouched() {
        assertThat(sessionRepository.findById(running.getId()).orElseThrow().getEndTime()).isNull();
        assertThat(sessionRepository.findById(finished.getId())).isPresent();
        assertThat(count("SELECT target_value FROM goals WHERE id = ?", goalId)).isEqualTo(3);
        assertThat(count("SELECT COUNT(*) FROM notifications WHERE id = ? AND read_at IS NULL", notificationId)).isOne();
        assertThat(count("SELECT COUNT(*) FROM group_invitations WHERE id = ? AND status = 'PENDING'", invitationId)).isOne();
        assertThat(count("SELECT COUNT(*) FROM group_members WHERE group_id = ?", groupId)).isOne();
        assertThat(jdbcTemplate.queryForObject("SELECT invite_code FROM workout_groups WHERE id = ?", String.class, groupId))
                .isEqualTo(inviteCode);
        assertThat(memberRepository.findById(owner.getId())).isPresent();
    }

    private long count(String sql, Object... args) {
        return jdbcTemplate.queryForObject(sql, Long.class, args);
    }

    private Member member(String name) {
        return memberRepository.saveAndFlush(Member.builder()
                .email(name + "-1396@test.com").username(name).password("dummy")
                .selectedPersona(SelectedPersona.BEGINNER).role(UserRole.USER).build());
    }

    private Session session(Exercise exercise, Status status, LocalDateTime endTime) {
        return sessionRepository.saveAndFlush(Session.builder()
                .member(owner).exercise(exercise)
                .startTime(LocalDateTime.now().minusMinutes(10)).endTime(endTime)
                .status(status).totalReps(0).difficultyLevel(1).build());
    }

    private String token(Member member) {
        return jwtUtil.createAccessToken(CustomUserInfoDto.builder()
                .email(member.getEmail()).role(member.getRole()).build());
    }

    /** 준비 단계의 요청. 실패하면 시험이 아무것도 확인하지 못하므로 여기서 멈춘다. */
    private String send(String token, String method, String path, String body) throws Exception {
        return send(token, body == null ? request(HttpMethod.valueOf(method), path) : json(method, body, path));
    }

    private String send(String token, AbstractMockHttpServletRequestBuilder<?> builder) throws Exception {
        var response = mockMvc.perform(builder.header("Authorization", "Bearer " + token)).andReturn().getResponse();
        assertThat(response.getStatus()).as("준비 요청 실패: %s", response.getContentAsString()).isBetween(200, 299);
        return response.getContentAsString();
    }

    private static long id(String body, String path) {
        return ((Number) JsonPath.read(body, path)).longValue();
    }
}
