package com.shadowfit.integration;

import com.jayway.jsonpath.JsonPath;
import com.shadowfit.dto.login.CustomUserInfoDto;
import com.shadowfit.global.security.jwt.JwtUtil;
import com.shadowfit.model.exercise.Category;
import com.shadowfit.model.exercise.Exercise;
import com.shadowfit.model.exercise.FeedbackType;
import com.shadowfit.model.exercise.Session;
import com.shadowfit.model.exercise.SessionFeedbackLog;
import com.shadowfit.model.exercise.Status;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.SelectedPersona;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.model.report.Report;
import com.shadowfit.repository.exercise.SessionFeedbackLogRepository;
import com.shadowfit.repository.exercise.SessionRepository;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.repository.report.ReportRepository;
import com.shadowfit.repository.verdict.VerdictReportRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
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
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 판정 오류 신고(docs/decisions/verdict-report.md) — HTTP 로 통째로. 지키는 것:
 * ① 보낸 순간의 AI 판정이 함께 남고, 다시 보내면 이유만 바뀐다 ② 정답을 정한 것만 라벨로 나간다 ③ 관리자가 확인한 뒤에는 못 바꾼다
 * ④ 남의 세션·없는 회차·안 맞는 이유는 거절 ⑤ 일반 회원은 관리자 API 403 ⑥ 더블탭 ⑦ 운동 기록을 지우거나 탈퇴하면 같이 지워진다
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "scheduling.enabled=false",
        "spring.grpc.server.enabled=false"
})
@DisplayName("판정 오류 신고 통합테스트")
class VerdictReportIntegrationTest {

    /** 1회차 92%, 2회차 90%(무릎 알림), 3회차 55%, 세지 않은 시도 1번. */
    private static final String ANALYSIS = """
            {"repTrend":[
              {"repNumber":1,"syncRate":92.0,"timeStamp":"00:05","counted":true},
              {"repNumber":2,"syncRate":90.0,"timeStamp":"00:09","counted":true},
              {"repNumber":null,"syncRate":40.0,"timeStamp":"00:12","counted":false,"attemptNumber":1,"rejectReason":"DEPTH_NOT_CONFIRMED"},
              {"repNumber":3,"syncRate":55.0,"timeStamp":"00:15","counted":true}],
             "squatDepthAnalysis":{"repDepths":[
              {"repNumber":1,"minKneeAngle":84.5,"depthScore":95,"timeStamp":"00:05","counted":true},
              {"repNumber":null,"minKneeAngle":121.0,"depthScore":40,"timeStamp":"00:12","counted":false,"attemptNumber":1}]}}""";

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private MemberRepository memberRepository;
    @Autowired private SessionRepository sessionRepository;
    @Autowired private ReportRepository reportRepository;
    @Autowired private SessionFeedbackLogRepository feedbackLogRepository;
    @Autowired private VerdictReportRepository verdictReportRepository;
    @Autowired private EntityManager em;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private TransactionTemplate tx;

    private final List<Member> saved = new ArrayList<>();
    private Member me;
    private String mine, other, admin;
    private Exercise exercise;
    private Category category;
    private Long sessionId;

    @BeforeEach
    void setUp() {
        me = save("vr-me", UserRole.USER);
        mine = token(me);
        other = token(save("vr-other", UserRole.USER));
        admin = token(save("vr-admin", UserRole.ADMIN));
        tx.executeWithoutResult(s -> {
            category = Category.builder().name("VR_LEG").build();
            em.persist(category);
            exercise = Exercise.builder().name("판정 스쿼트").code("VR_SQUAT").category(category).build();
            em.persist(exercise);
        });
        LocalDateTime start = LocalDateTime.now().minusMinutes(30);
        Session session = sessionRepository.saveAndFlush(Session.builder().judgementRule("r1-80-60").member(me).exercise(exercise).startTime(start)
                .endTime(start.plusMinutes(5)).status(Status.COMPLETED).totalReps(3).avgSyncRate(new BigDecimal("79")).build());
        sessionId = session.getId();
        Report report = new Report();
        report.setMember(me);
        report.setSession(session);
        reportRepository.saveAndFlush(report);
        // H2 는 JSON 열에 문자열을 그냥 넣으면 따옴표로 감싸 저장한다. FORMAT JSON 이면 MySQL 처럼 객체로 들어간다.
        jdbc.update("UPDATE session_reports SET detailed_analysis = ? FORMAT JSON WHERE id = ?", ANALYSIS, report.getId());
        feedbackLogRepository.saveAndFlush(SessionFeedbackLog.builder().session(session).feedbackType(FeedbackType.KNEE_IN)
                .repNumber(2).syncRateAtTrigger(new BigDecimal("70")).occurredAt(start.plusSeconds(9)).build());
    }

    @AfterEach
    void tearDown() {
        sessionRepository.findById(sessionId).ifPresent(sessionRepository::delete);
        memberRepository.deleteAll(saved);
        saved.clear();
        tx.executeWithoutResult(s -> {
            em.remove(em.find(Exercise.class, exercise.getId()));
            em.remove(em.find(Category.class, category.getId()));
        });
    }

    @Test
    @DisplayName("① 보낸 순간의 AI 판정이 함께 남고, 다시 보내면 이유만 바뀐다")
    void keepsVerdictAndChangesReason() throws Exception {
        report(true, 2, "SCORE_TOO_HIGH").andExpect(status().isOk());
        report(true, 2, "WRONG_FEEDBACK").andExpect(status().isOk()).andExpect(jsonPath("$.reviewed").value(false));
        report(false, 1, "SHOULD_COUNT").andExpect(status().isOk());
        call(get(path()), mine).andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].repNo").value(2)).andExpect(jsonPath("$[0].reason").value("WRONG_FEEDBACK"))
                .andExpect(jsonPath("$[1].counted").value(false));

        String body = call(get("/admin/verdict-reports"), admin).andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.content[0].exerciseName").value("판정 스쿼트"))
                .andExpect(jsonPath("$.content[0].aiSyncRate").value(90.0))
                .andExpect(jsonPath("$.content[0].aiGood").value(false)) // 점수는 높지만 교정 알림이 있었다
                .andExpect(jsonPath("$.content[0].aiFeedback[0]").value("KNEE_IN"))
                .andExpect(jsonPath("$.content[0].aiKneeAngle").value(nullValue()))
                .andExpect(jsonPath("$.content[1].aiKneeAngle").value(121.0))
                .andExpect(jsonPath("$.content[1].aiRejectReason").value("DEPTH_NOT_CONFIRMED"))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).as("누가 보냈는지는 싣지 않는다").doesNotContain("vr-me");
    }

    @Test
    @DisplayName("② 정답을 정한 것만, 회차 하나를 한 회짜리 영상으로 내보낸다")
    void exportsReviewedOnly() throws Exception {
        report(true, 1, "NOT_A_REP");
        report(true, 2, "WRONG_FEEDBACK");
        report(true, 3, "SCORE_TOO_LOW");
        report(false, 1, "SHOULD_COUNT");
        List<Integer> ids = JsonPath.read(call(get("/admin/verdict-reports"), admin).andReturn().getResponse().getContentAsString(), "$.content[*].id");
        review(ids.get(0), "NOT_A_REP");
        review(ids.get(1), "GOOD");
        review(ids.get(2), "UNKNOWN");
        call(get("/admin/verdict-reports/labels"), admin).andExpect(jsonPath("$.count").value(2));
        review(ids.get(3), "BAD");

        String json = call(get("/admin/verdict-reports/labels"), admin).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String s = "session" + sessionId;
        assertThat((String) JsonPath.read(json, "$.labels")).isEqualTo("""
                video_id,labeler,exercise,camera_angle,lighting,true_rep_count,rep_no,rep_label,bad_type,note
                S-rep1,admin,vr_squat,,,0,,,,NOT_A_REP
                S-rep2,admin,vr_squat,,,1,1,good,,WRONG_FEEDBACK
                S-attempt1,admin,vr_squat,,,1,1,bad,,SHOULD_COUNT
                """.replace("S-", s + "-"));
        assertThat((String) JsonPath.read(json, "$.results")).isEqualTo("""
                video_id,ai_total_reps,rep_no,ai_rep_label,ai_sync_rate,ai_feedback_type,measured_status,judgement_rule
                S-rep1,1,1,good,92.0,,ok,r1-80-60
                S-rep2,1,1,bad,90.0,KNEE_IN,ok,r1-80-60
                S-attempt1,0,,,40.0,,ok,r1-80-60
                """.replace("S-", s + "-"));
        call(get("/admin/verdict-reports").param("status", "REVIEWED"), admin).andExpect(jsonPath("$.totalElements").value(4));
        call(get("/admin/verdict-reports"), admin).andExpect(jsonPath("$.totalElements").value(0));

        // 규칙을 모르는 세션(V56 전에 끝났거나 구버전 AI)은 null 과 빈칸으로 나간다.
        jdbc.update("UPDATE exercise_sessions SET judgement_rule = NULL WHERE id = ?", sessionId);
        call(get("/admin/verdict-reports").param("status", "REVIEWED"), admin).andExpect(jsonPath("$.content[0].judgementRule").value(nullValue()));
        call(get("/admin/verdict-reports/labels"), admin)
                .andExpect(jsonPath("$.results").value(org.hamcrest.Matchers.containsString("-rep1,1,1,good,92.0,,ok,\n")));
    }

    @Test
    @DisplayName("②-1 운동 뒤에 점수 기준이 바뀌어도 운동한 때의 기준으로 «좋은 자세» 를 정한다. 규칙을 모르면 지금 기준이다")
    void usesThresholdOfTheSession() throws Exception {
        jdbc.update("UPDATE exercises SET sync_good_threshold = 95 WHERE id = ?", exercise.getId());
        report(true, 1, "SCORE_TOO_LOW").andExpect(status().isOk()); // 92점, 규칙은 r1-80-60
        call(get("/admin/verdict-reports"), admin).andExpect(jsonPath("$.content[0].aiGood").value(true));

        verdictReportRepository.deleteAll();
        jdbc.update("UPDATE exercise_sessions SET judgement_rule = NULL WHERE id = ?", sessionId);
        report(true, 1, "SCORE_TOO_LOW").andExpect(status().isOk());
        call(get("/admin/verdict-reports"), admin).andExpect(jsonPath("$.content[0].aiGood").value(false));
    }

    @Test
    @DisplayName("③ 관리자가 확인한 뒤에는 이유를 못 바꾸고, 정답은 그대로다")
    void lockedAfterReview() throws Exception {
        report(true, 1, "SCORE_TOO_HIGH");
        Long id = verdictReportRepository.findAll().get(0).getId();
        review(id.intValue(), "BAD");
        report(true, 1, "NOT_A_REP").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("VR002"));
        call(get(path()), mine).andExpect(jsonPath("$[0].reviewed").value(true)).andExpect(jsonPath("$[0].reason").value("SCORE_TOO_HIGH"))
                .andExpect(jsonPath("$[0].truth").doesNotExist());
    }

    @Test
    @DisplayName("④ 남의 세션·없는 회차는 404, 안 맞는 이유·빈 요청은 400")
    void rejects() throws Exception {
        call(json(post(path()), body(true, 1, "NOT_A_REP")), other).andExpect(status().isNotFound());
        call(get(path()), other).andExpect(status().isNotFound());
        report(true, 4, "NOT_A_REP").andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("VR001"));
        report(false, 3, "SHOULD_COUNT").andExpect(status().isNotFound());
        report(true, 1, "SHOULD_COUNT").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VR003"));
        report(false, 1, "SCORE_TOO_LOW").andExpect(status().isBadRequest());
        report(true, 1, "NOPE").andExpect(status().isBadRequest());
        call(json(post(path()), "{}"), mine).andExpect(status().isBadRequest());
        assertThat(verdictReportRepository.count()).isZero();
    }

    @Test
    @DisplayName("⑤ 일반 회원은 관리자 API 403, 로그인하지 않으면 401, 없는 신고는 404")
    void authorization() throws Exception {
        call(get("/admin/verdict-reports"), mine).andExpect(status().isForbidden());
        call(get("/admin/verdict-reports/labels"), mine).andExpect(status().isForbidden());
        call(json(put("/admin/verdict-reports/1/truth"), "{\"truth\":\"GOOD\"}"), mine).andExpect(status().isForbidden());
        mockMvc.perform(get(path())).andExpect(status().isUnauthorized());
        call(json(put("/admin/verdict-reports/999999/truth"), "{\"truth\":\"GOOD\"}"), admin)
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("VR004"));
    }

    @Test
    @DisplayName("⑥ 같은 회차를 동시에 보내도 한 건만 남고 둘 다 성공한다")
    void doubleTap() throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(2);
        List<Integer> codes = java.util.Collections.synchronizedList(new ArrayList<>());
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            Thread t = new Thread(() -> {
                try {
                    barrier.await();
                    codes.add(report(true, 1, "NOT_A_REP").andReturn().getResponse().getStatus());
                } catch (Exception e) {
                    codes.add(-1);
                }
            });
            t.start();
            threads.add(t);
        }
        for (Thread t : threads) t.join();
        assertThat(codes).containsExactly(200, 200);
        assertThat(verdictReportRepository.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("⑦ 운동 기록을 지우면 신고도 지워진다")
    void deletedWithSession() throws Exception {
        report(true, 1, "NOT_A_REP").andExpect(status().isOk());
        sessionRepository.deleteById(sessionId);
        assertThat(verdictReportRepository.count()).isZero();
    }

    @Test
    @DisplayName("⑦ 탈퇴하면 신고도 지워진다")
    void deletedWithMember() throws Exception {
        report(true, 1, "NOT_A_REP").andExpect(status().isOk());
        memberRepository.deleteById(me.getId());
        saved.remove(me);
        assertThat(verdictReportRepository.count()).isZero();
    }

    private String path() {
        return "/reports/session/" + sessionId + "/verdict-reports";
    }

    private static String body(boolean counted, int repNo, String reason) {
        return "{\"counted\":" + counted + ",\"repNo\":" + repNo + ",\"reason\":\"" + reason + "\"}";
    }

    private ResultActions report(boolean counted, int repNo, String reason) throws Exception {
        return call(json(post(path()), body(counted, repNo, reason)), mine);
    }

    private void review(int id, String truth) throws Exception {
        call(json(put("/admin/verdict-reports/" + id + "/truth"), "{\"truth\":\"" + truth + "\"}"), admin).andExpect(status().isNoContent());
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
