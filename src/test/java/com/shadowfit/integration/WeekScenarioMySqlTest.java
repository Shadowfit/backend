package com.shadowfit.integration;

import com.jayway.jsonpath.JsonPath;
import com.shadowfit.model.group.GroupEventTypes;
import com.shadowfit.model.outbox.DispatchOutcome;
import com.shadowfit.service.dispatch.OutboxPublisher;
import com.shadowfit.service.exercise.AnalysisRequestSender;
import com.shadowfit.service.exercise.AnalysisStartCommand;
import com.shadowfit.service.exercise.AnalysisStopService;
import com.shadowfit.service.exercise.FeedbackLogService;
import com.shadowfit.service.exercise.PoseDataService;
import com.shadowfit.service.exercise.SessionService;
import com.shadowfit.service.exercise.SessionTimeoutScheduler;
import com.shadowfit.service.exercise.callback.FeedbackBatch;
import com.shadowfit.service.exercise.callback.PoseFrame;
import com.shadowfit.service.exercise.callback.SessionCompletion;
import com.shadowfit.service.llm.LlmGateway;
import com.shadowfit.service.llm.LlmResult;
import com.shadowfit.service.notification.push.ExpoPushClient;
import com.shadowfit.service.notification.push.ExpoPushMessage;
import com.shadowfit.service.notification.push.ExpoPushTicket;
import com.shadowfit.service.notification.push.PushOutboxPublisher;
import com.shadowfit.service.report.llm.WeeklyReportOutboxPublisher;
import com.shadowfit.support.MySqlContainerSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.flyway.autoconfigure.FlywayDataSource;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import javax.sql.DataSource;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 제품 시나리오의 일주일(docs/tasks/37-product-scenario-and-use-cases.md §2)을 처음부터 끝까지 따라간다. 주석의 번호(1-5 등)는 그 문서의 단계다.
 * 무엇이 자동이고 무엇이 사람 몫인지는 같은 문서 §2-1 에 있다.
 *
 * <p>보는 것은 <b>날이 넘어가며 쌓이는 값</b>이다 — 지난번 대비, 연속 일수, 주간 합계, 지난주 총평. 기능별 가지(403·동시 요청 등)는
 * 기능별 시험이 본다. 날짜는 기다리지 않고 {@link WeekClock} 으로 옮긴다.
 *
 * <p>사용자가 하는 일은 모두 HTTP 로 한다. 가짜는 바깥 세계뿐이다 — AI 로 나가는 호출, Expo, LLM. AI 가 보내는 결과는 입구(HTTP·gRPC)가
 * 아니라 그 뒤의 서비스에 넣는다. 입구는 {@code ExerciseSessionFlowIntegrationTest} 가 본다.
 *
 * <p>주간 요약이 {@code JSON_TABLE} 을 써서 실제 MySQL 로 돈다. DB 는 컨테이너 안에 따로 만든다 — 같은 DB 를 쓰는 다른 시험의 배경 발행기가
 * 이 시험의 아웃박스 행을 먼저 집어 가기 때문이다.
 */
@SpringBootTest(properties = {"scheduling.enabled=false"})
@AutoConfigureMockMvc
@ActiveProfiles("race")
@DisplayName("일주일 시나리오 — 가입부터 주말 결산까지")
class WeekScenarioMySqlTest extends MySqlContainerSupport {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final String SCHEMA = "week_scenario";
    private static final String PASSWORD = "password123";
    private static final String JISU = "jisu@week.test";
    private static final String MINHO = "minho@week.test";

    /** 실제 시각보다 뒤인 해를 쓴다 — 가입 시각 등 DB 가 찍는 실제 시각이 시나리오보다 «미래» 가 되지 않는다. 2037-03-01 은 일요일이다. */
    static final class WeekClock extends Clock {
        private volatile Instant now = Instant.EPOCH;

        void moveTo(String localDateTime) {
            Instant next = LocalDateTime.parse(localDateTime).atZone(SEOUL).toInstant();
            assertThat(next).as("시계는 앞으로만 간다").isAfter(now);
            now = next;
        }

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public ZoneId getZone() {
            return SEOUL;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    @TestConfiguration
    static class Config {
        @Bean
        @Primary
        WeekClock weekClock() {
            return new WeekClock();
        }

        /** 앱은 운영과 같은 좁은 권한의 계정으로 붙는다. */
        @Bean
        @Primary
        DataSource weekDataSource() {
            JdbcTemplate root = new JdbcTemplate(rootDataSource(MYSQL.getDatabaseName()));
            root.execute("DROP DATABASE IF EXISTS " + SCHEMA);
            root.execute("CREATE DATABASE " + SCHEMA);
            return DataSourceBuilder.create().url(url(SCHEMA)).username(APP_USER).password(APP_PASSWORD).build();
        }

        /** 스키마를 바꾸는 쪽. 공통 베이스가 준 {@code spring.flyway.url} 보다 이 빈이 먼저다. */
        @Bean(defaultCandidate = false)
        @FlywayDataSource
        DataSource weekFlywayDataSource(DataSource weekDataSource) {
            applyAppUser(SCHEMA);
            return rootDataSource(SCHEMA);
        }
    }

    private static String url(String database) {
        return MYSQL.getJdbcUrl().replaceFirst("/" + MYSQL.getDatabaseName() + "(\\?|$)", "/" + database + "$1");
    }

    private static DataSource rootDataSource(String database) {
        return new DriverManagerDataSource(url(database), "root", MYSQL.getPassword());
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private WeekClock clock;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PoseDataService poseDataService;
    @Autowired private FeedbackLogService feedbackLogService;
    @Autowired private SessionService sessionService;
    @Autowired private SessionTimeoutScheduler timeoutScheduler;
    @Autowired private OutboxPublisher outboxPublisher;
    @Autowired private PushOutboxPublisher pushPublisher;
    @Autowired private WeeklyReportOutboxPublisher weeklyReportPublisher;

    @MockitoBean private AnalysisRequestSender analysisRequestSender;
    @MockitoBean private AnalysisStopService analysisStopService;
    @MockitoBean private ExpoPushClient expoPushClient;
    @MockitoBean private LlmGateway llm;

    private long squatId;
    private long groupId;
    private long jisuId;
    private long minhoId;
    private String jisu;
    private String minho;

    @Test
    @DisplayName("지수의 일주일 — 가입, 첫 운동, 재촉, 이어하기, 미완료, 주말 결산, 지난주 총평")
    void week() throws Exception {
        when(analysisStopService.stop(anyLong(), anyBoolean())).thenReturn(DispatchOutcome.SENT);
        when(expoPushClient.send(anyList())).thenAnswer(call -> Collections.nCopies(
                call.<List<ExpoPushMessage>>getArgument(0).size(), new ExpoPushTicket("ok", "t", null, null)));

        String inviteCode = saturday_minhoIsAlreadyUsingIt();
        d0_sunday_signUpAndJoin(inviteCode);
        d1_monday_firstWorkout();
        d2_tuesday_nudgedAndComparedWithLastTime();
        d3_wednesday_appRestartsMidWorkout();
        d4_thursday_appClosedWithoutWorkout();
        workoutAt("2037-03-06T19:00:00", 88, 84, 83);   // 금 — 평균 85
        workoutAt("2037-03-07T19:00:00", 92, 90, 88);   // 토 — 평균 90
        d7_sunday_wrapUp();
        nextMonday_lastWeekReport();
    }

    /** P-4. 운영자가 시드로 넣던 «먼저 쓰던 민호» 를 API 로 만든다. */
    private String saturday_minhoIsAlreadyUsingIt() throws Exception {
        clock.moveTo("2037-02-28T09:00:00");
        signUp("민호조", MINHO);
        minho = login(MINHO);
        String exercises = body(mockMvc.perform(as(minho, get("/exercises"))).andExpect(status().isOk()));
        squatId = JsonPath.parse(exercises).<List<Number>>read("$[?(@.code == 'SQUAT')].id").getFirst().longValue();

        String group = body(mockMvc.perform(json(minho, post("/groups"), "{\"name\":\"캡스톤 스쿼트단\"}"))
                .andExpect(status().isCreated()));
        groupId = JsonPath.parse(group).read("$.id", Long.class);
        workout(minho, 10, 80, 80, 80);
        return JsonPath.parse(group).read("$.inviteCode", String.class);
    }

    private void d0_sunday_signUpAndJoin(String inviteCode) throws Exception {
        clock.moveTo("2037-03-01T10:00:00");
        // 0-1
        signUp("지수김", JISU);
        jisu = login(JISU);
        // 0-2
        mockMvc.perform(json(jisu, patch("/member/onboarding/" + JISU),
                        "{\"selectedPersona\":\"BEGINNER\",\"workoutLevel\":\"BEGINNER\",\"height\":165,\"weight\":60,\"preferredUrl\":\"https://example.com/squat\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.onboardingCompleted").value(true));
        // 0-3
        mockMvc.perform(as(jisu, get("/reports/calendar?year=2037&month=3")))
                .andExpect(jsonPath("$.monthlyExerciseDays").value(0))
                .andExpect(jsonPath("$.consecutiveDays").value(0));
        mockMvc.perform(as(jisu, get("/friends"))).andExpect(jsonPath("$", hasSize(0)));
        // 0-4
        mockMvc.perform(json(jisu, post("/groups/join"), "{\"inviteCode\":\"" + inviteCode + "\"}"))
                .andExpect(status().isCreated());
        mockMvc.perform(as(jisu, get("/groups/" + groupId)))
                .andExpect(jsonPath("$.members[*].username", hasItem("민호조")));
        String friends = body(mockMvc.perform(as(jisu, get("/friends")))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].attendedToday").value(false))
                .andExpect(jsonPath("$[0].streak").value(1)));          // 어제 운동한 민호
        minhoId = JsonPath.parse(friends).read("$[0].memberId", Long.class);
        // 0-5 권한 창은 사람이 본다. 여기서는 앱이 보내는 토큰 등록만.
        mockMvc.perform(json(jisu, post("/push-tokens"), "{\"token\":\"ExponentPushToken[jisu-phone]\",\"platform\":\"ANDROID\"}"))
                .andExpect(status().isOk());
        // 0-6
        mockMvc.perform(json(jisu, patch("/preferences/tts"), "{\"ttsSpeed\":1.2}")).andExpect(status().isOk());
        mockMvc.perform(as(jisu, get("/preferences/tts")))
                .andExpect(jsonPath("$.ttsEnabled").value(true))
                .andExpect(jsonPath("$.ttsSpeed").value(1.2));
        // 7-5 에서 볼 목표
        mockMvc.perform(json(jisu, post("/goals"), "{\"goalType\":\"WEEKLY_SESSIONS\",\"targetValue\":3}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.currentValue").value(0));
    }

    private void d1_monday_firstWorkout() throws Exception {
        clock.moveTo("2037-03-02T19:00:00");
        // 어제 받은 접속 토큰(24시간)은 끝났다 — 다시 로그인한다.
        mockMvc.perform(as(jisu, get("/goals"))).andExpect(status().isUnauthorized());
        jisu = login(JISU);

        // 1-1 앱이 받은 세션 비밀값과 AI 로 간 값이 같아야 AI 가 좌표를 받아 준다.
        String started = start(jisu);
        long sessionId = JsonPath.parse(started).read("$.sessionId", Long.class);
        ArgumentCaptor<AnalysisStartCommand> command = ArgumentCaptor.forClass(AnalysisStartCommand.class);
        verify(analysisRequestSender, atLeastOnce()).send(command.capture());
        assertThat(command.getValue().sessionId()).isEqualTo(sessionId);
        assertThat(command.getValue().sessionNonce()).isNotBlank()
                .isEqualTo(JsonPath.parse(started).read("$.sessionNonce", String.class));
        assertThat(command.getValue().persona()).isEqualTo("BEGINNER");

        // 1-3, 1-4 AI 가 반복과 자세 지적을 보내고, 앱은 지적 종류에 맞는 문장을 받아 둔다(소리는 사람이 듣는다).
        reps(sessionId, 80, 60, 70);
        mockMvc.perform(as(jisu, get("/exercises/" + squatId + "/feedback-templates")))
                .andExpect(jsonPath("$[*].feedbackType", hasItem("KNEE_OUT")));
        feedbackLogService.saveBatch(FeedbackBatch.builder().sessionId(sessionId).setNo(1).isFinal(true)
                .event(FeedbackBatch.Event.builder().feedbackType("KNEE_OUT").syncRateAtTrigger(60)
                        .occurredAt(clock.instant()).repNumber(2).build()).build());

        // 1-5 종료 → 아웃박스 → AI 에 중단 통보 → AI 가 결과를 보낸다
        clock.advance(Duration.ofMinutes(10));
        end(jisu, sessionId);
        mockMvc.perform(as(jisu, get("/sessions/active"))).andExpect(jsonPath("$.endTime").value("2037-03-02T19:10:00"));
        outboxPublisher.dispatchPending();
        verify(analysisStopService).stop(sessionId, false);
        clock.advance(Duration.ofSeconds(30));
        aiCompletes(sessionId, 3);
        mockMvc.perform(as(jisu, get("/sessions/active"))).andExpect(status().isNoContent());

        // 1-6
        mockMvc.perform(as(jisu, get("/reports/session/" + sessionId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalReps").value(3))
                .andExpect(jsonPath("$.avgSyncRate").value(70))
                .andExpect(jsonPath("$.workoutMinutes").value(10))      // 결과를 기다린 30초는 운동 시간이 아니다
                .andExpect(jsonPath("$.caloriesBurned").value(32))      // 3.0 MET x 60kg x 10분 = 31.5
                .andExpect(jsonPath("$.repTrend[*].syncRate", contains(80.0, 60.0, 70.0)))
                .andExpect(jsonPath("$.worstSection.repNumber").value(2))
                .andExpect(jsonPath("$.comparisonWithPrevious").doesNotExist());
        mockMvc.perform(as(jisu, get("/sessions/" + sessionId + "/feedbacks")))
                .andExpect(content().string(containsString("KNEE_OUT")));

        // 1-7 글은 발행기가 만든다
        minho = login(MINHO);
        outboxPublisher.dispatchPending();
        String feed = body(mockMvc.perform(as(minho, get("/groups/" + groupId + "/feed")))
                .andExpect(jsonPath("$.items[0].type").value(GroupEventTypes.SESSION_COMPLETED))
                .andExpect(jsonPath("$.items[0].payload").value(containsString("지수김"))));
        jisuId = JsonPath.parse(feed).read("$.items[0].senderId", Long.class);
        long seq = JsonPath.parse(feed).read("$.items[0].seq", Long.class);
        // 1-8
        mockMvc.perform(as(minho, put("/groups/" + groupId + "/events/" + seq + "/reactions/HEART")))
                .andExpect(status().isOk());
        mockMvc.perform(as(jisu, get("/groups/" + groupId + "/feed")))
                .andExpect(jsonPath("$.items[0].reactionSummary.reactions.HEART").value(1));
    }

    private void d2_tuesday_nudgedAndComparedWithLastTime() throws Exception {
        clock.moveTo("2037-03-03T20:00:00");
        loginBoth();
        // 2-1 어제의 «완료» 는 오늘로 넘어오지 않고, 연속 일수는 오늘이 끝날 때까지 남는다
        mockMvc.perform(as(minho, get("/friends")))
                .andExpect(jsonPath("$[0].memberId").value(jisuId))
                .andExpect(jsonPath("$[0].attendedToday").value(false))
                .andExpect(jsonPath("$[0].streak").value(1));
        mockMvc.perform(as(minho, post("/friends/" + jisuId + "/nudge"))).andExpect(status().isCreated());
        mockMvc.perform(as(minho, post("/friends/" + jisuId + "/nudge"))).andExpect(status().isConflict());
        // 2-1′
        mockMvc.perform(json(minho, post("/friends/" + jisuId + "/cheer"), "{\"message\":\"오늘도 힘내!\"}"))
                .andExpect(status().isCreated());
        // 2-2 Expo 에 넘기는 데까지. 폰에 뜨는 것은 사람이 본다.
        pushPublisher.dispatchPending();
        ArgumentCaptor<List<ExpoPushMessage>> sent = ArgumentCaptor.captor();
        verify(expoPushClient, atLeastOnce()).send(sent.capture());
        assertThat(sent.getAllValues().stream().flatMap(List::stream).toList())
                .allSatisfy(m -> assertThat(m.to()).isEqualTo("ExponentPushToken[jisu-phone]"))
                .anySatisfy(m -> assertThat(m.body()).contains("민호조", "재촉"));
        // 2-3
        String inbox = body(mockMvc.perform(as(jisu, get("/notifications")))
                .andExpect(jsonPath("$.content", hasSize(2))));
        long nudgeId = JsonPath.parse(inbox).<List<Number>>read("$.content[?(@.type == 'NUDGE')].id").getFirst().longValue();
        mockMvc.perform(as(jisu, patch("/notifications/" + nudgeId + "/read")))
                .andExpect(jsonPath("$.readAt").value("2037-03-03T20:00:00"));
        // 2-4
        long sessionId = workout(jisu, 12, 90, 80, 70);
        mockMvc.perform(as(jisu, get("/reports/session/" + sessionId)))
                .andExpect(jsonPath("$.avgSyncRate").value(80))
                .andExpect(jsonPath("$.comparisonWithPrevious.syncRateDiff").value(10))
                .andExpect(jsonPath("$.comparisonWithPrevious.workoutMinutesDiff").value(2));
        mockMvc.perform(as(minho, get("/friends")))
                .andExpect(jsonPath("$[0].attendedToday").value(true))
                .andExpect(jsonPath("$[0].streak").value(2));
    }

    /** 3-1 중 Spring 몫 — 앱이 다시 켜져 세션을 되찾는 데까지. AI 상태 복구는 재부착 시험이 본다. */
    private void d3_wednesday_appRestartsMidWorkout() throws Exception {
        clock.moveTo("2037-03-04T19:00:00");
        jisu = login(JISU);
        String started = start(jisu);
        long sessionId = JsonPath.parse(started).read("$.sessionId", Long.class);
        reps(sessionId, 75);
        clock.advance(Duration.ofMinutes(5));

        jisu = login(JISU);
        mockMvc.perform(as(jisu, get("/sessions/active")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessionId").value(sessionId))
                .andExpect(jsonPath("$.sessionNonce").value(JsonPath.parse(started).read("$.sessionNonce", String.class)))
                .andExpect(jsonPath("$.endTime").doesNotExist());
        mockMvc.perform(json(jisu, post("/exercises/sessions"), "{\"exerciseId\":" + squatId + "}"))
                .andExpect(status().isConflict());

        rep(sessionId, 2, 77);
        rep(sessionId, 3, 73);
        clock.advance(Duration.ofMinutes(5));
        end(jisu, sessionId);
        aiCompletes(sessionId, 3);
        outboxPublisher.dispatchPending();
        mockMvc.perform(as(jisu, get("/reports/session/" + sessionId)))
                .andExpect(jsonPath("$.totalReps").value(3))
                .andExpect(jsonPath("$.avgSyncRate").value(75));
    }

    /** 3-2 */
    private void d4_thursday_appClosedWithoutWorkout() throws Exception {
        clock.moveTo("2037-03-05T19:00:00");
        jisu = login(JISU);
        long sessionId = JsonPath.parse(start(jisu)).read("$.sessionId", Long.class);

        clock.advance(Duration.ofMinutes(5));
        sweepTimeouts();
        assertThat(statusOf(sessionId)).as("아직 운동 중일 수 있다").isEqualTo("IN_PROGRESS");
        clock.advance(Duration.ofHours(2));
        sweepTimeouts();
        assertThat(statusOf(sessionId)).isEqualTo("FAILED");

        mockMvc.perform(as(jisu, get("/sessions/active"))).andExpect(status().isNoContent());
        mockMvc.perform(as(jisu, get("/attendance/mine")))
                .andExpect(jsonPath("$.attendedToday").value(false))
                .andExpect(jsonPath("$.currentStreak").value(3));       // 어제까지 이어진 것
    }

    private void d7_sunday_wrapUp() throws Exception {
        clock.moveTo("2037-03-08T14:00:00");
        loginBoth();
        // 7-1 화면 위쪽 합계와 summary 는 같은 세션을 센다 — 목요일의 미완료 세션은 횟수에도 분에도 없다.
        mockMvc.perform(as(jisu, get("/reports/weekly-summary")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalWorkouts").value(5))
                .andExpect(jsonPath("$.totalMinutes").value(52))    // 10 + 12 + 10 + 10 + 10
                .andExpect(jsonPath("$.dailyLogs[*].workoutMinutes", contains(10, 12, 10, 0, 10, 10, 0)))
                .andExpect(jsonPath("$.summary.thisWeek.sessions").value(5))
                .andExpect(jsonPath("$.summary.thisWeek.activeDays").value(5))
                .andExpect(jsonPath("$.summary.thisWeek.totalReps").value(15))
                .andExpect(jsonPath("$.summary.thisWeek.repWeightedSyncRate").value(80.0))
                .andExpect(jsonPath("$.summary.lastWeek.sessions").value(0))
                .andExpect(jsonPath("$.summary.sentences[0]").value("이번 주 5일 동안 5번 운동했어요."));
        // 7-2 월·화·수 / 목 빠짐 / 금·토, 일요일은 아직
        mockMvc.perform(as(jisu, get("/attendance/mine")))
                .andExpect(jsonPath("$.today").value("2037-03-08"))
                .andExpect(jsonPath("$.currentStreak").value(2))
                .andExpect(jsonPath("$.currentStreakStart").value("2037-03-06"))
                .andExpect(jsonPath("$.longestStreak").value(3))
                .andExpect(jsonPath("$.longestStreakStart").value("2037-03-02"))
                .andExpect(jsonPath("$.longestStreakEnd").value("2037-03-04"))
                .andExpect(jsonPath("$.thisWeek[*].attended", contains(true, true, true, false, true, true, false)));
        mockMvc.perform(as(jisu, get("/reports/calendar?year=2037&month=3")))
                .andExpect(jsonPath("$.monthlyExerciseDays").value(5))
                .andExpect(jsonPath("$.totalAvgSyncRate").value(80))
                .andExpect(jsonPath("$.consecutiveDays").value(2));
        // 7-4 민호는 2월에만 했다
        mockMvc.perform(as(minho, get("/groups/" + groupId + "/attendance?year=2037&month=3")))
                .andExpect(jsonPath("$.activeMemberCount").value(2))
                .andExpect(jsonPath("$.days[?(@.attendedCount > 0)].date",
                        contains("2037-03-02", "2037-03-03", "2037-03-04", "2037-03-06", "2037-03-07")));
        // 7-5
        mockMvc.perform(as(jisu, get("/goals")))
                .andExpect(jsonPath("$[0].currentValue").value(5))
                .andExpect(jsonPath("$[0].status").value("ACHIEVED"));
        // 7-6 월·화·수는 목표 횟수에 많이 모자라 난이도가 3 → 2 로 내려갔다. 평균은 지금 난이도로 한 금·토만 낸다
        mockMvc.perform(as(jisu, get("/patterns/consistency")))
                .andExpect(jsonPath("$.currentStreakDays").value(2))
                .andExpect(jsonPath("$.missedDaysInLast4Weeks").value(23));
        mockMvc.perform(as(jisu, get("/recommendations/next-session")))
                .andExpect(jsonPath("$.reason").value(containsString("난이도 2로 2번, 운동별 평균 싱크로율 87.5%")));
        // 7-7
        mockMvc.perform(json(jisu, post("/reports/daily-logs"),
                        "{\"logDate\":\"2037-03-08\",\"memo\":\"첫 주 끝\",\"mood\":\"GOOD\"}"))
                .andExpect(status().isNoContent());
        mockMvc.perform(as(jisu, get("/reports/daily?date=2037-03-08")))
                .andExpect(jsonPath("$.memo").value("첫 주 끝"))
                .andExpect(jsonPath("$.mood").value("GOOD"));
        // 7-3 은 주가 끝나야 볼 수 있다
        mockMvc.perform(as(jisu, get("/reports/weekly-report?week=2037-03-08"))).andExpect(status().isBadRequest());
    }

    /** 7-3 */
    private void nextMonday_lastWeekReport() throws Exception {
        when(llm.isEnabled()).thenReturn(true);
        when(llm.model()).thenReturn("fake-model");
        when(llm.generate(anyString(), any())).thenReturn(new LlmResult(
                "{\"summary\":\"이번 주에 15회를 채웠어요.\",\"cited_metrics\":[{\"name\":\"총 rep 수\",\"value\":15}]}",
                "fake-model", 100, 20, "STOP"));
        clock.moveTo("2037-03-09T09:00:00");
        jisu = login(JISU);
        mockMvc.perform(as(jisu, get("/reports/weekly-report")))
                .andExpect(jsonPath("$.periodStart").value("2037-03-02"))
                .andExpect(jsonPath("$.summary.thisWeek.sessions").value(5))
                .andExpect(jsonPath("$.aiSummarySource").value("PENDING"));
        weeklyReportPublisher.dispatchPending();
        mockMvc.perform(as(jisu, get("/reports/weekly-report")))
                .andExpect(jsonPath("$.aiSummarySource").value("LLM"))
                .andExpect(jsonPath("$.aiSummary").value("이번 주에 15회를 채웠어요."));
    }

    // ── 사용자가 하는 일 ──────────────────────────────────────────────

    private void signUp(String username, String email) throws Exception {
        mockMvc.perform(post("/member/signup").contentType(MediaType.APPLICATION_JSON).content(
                        "{\"username\":\"" + username + "\",\"email\":\"" + email + "\",\"password\":\"" + PASSWORD
                                + "\",\"sex\":\"FEMALE\",\"birthDate\":\"2010-01-01\"}"))
                .andExpect(status().is2xxSuccessful());
    }

    private String login(String email) throws Exception {
        String response = body(mockMvc.perform(post("/member/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk()));
        return JsonPath.parse(response).read("$.accessToken", String.class);
    }

    private void loginBoth() throws Exception {
        jisu = login(JISU);
        minho = login(MINHO);
    }

    private String start(String token) throws Exception {
        return body(mockMvc.perform(json(token, post("/exercises/sessions"),
                        "{\"exerciseId\":" + squatId + ",\"depthMode\":\"FULL\",\"inputSource\":\"DEVICE\"}"))
                .andExpect(status().isAccepted()));
    }

    private void end(String token, long sessionId) throws Exception {
        mockMvc.perform(as(token, patch("/sessions/" + sessionId + "/end"))).andExpect(status().isOk());
    }

    private void workoutAt(String localDateTime, double... syncRates) throws Exception {
        clock.moveTo(localDateTime);
        jisu = login(JISU);
        workout(jisu, 10, syncRates);
    }

    /** 시작부터 피드 글까지 한 번. */
    private long workout(String token, int minutes, double... syncRates) throws Exception {
        long sessionId = JsonPath.parse(start(token)).read("$.sessionId", Long.class);
        reps(sessionId, syncRates);
        clock.advance(Duration.ofMinutes(minutes));
        end(token, sessionId);
        aiCompletes(sessionId, syncRates.length);
        outboxPublisher.dispatchPending();
        return sessionId;
    }

    // ── AI 가 보내는 것 ──────────────────────────────────────────────

    private void reps(long sessionId, double... syncRates) {
        for (int i = 0; i < syncRates.length; i++) {
            rep(sessionId, i + 1, syncRates[i]);
        }
    }

    private void rep(long sessionId, int repNumber, double syncRate) {
        poseDataService.savePoseDataBatch(sessionId, Collections.nCopies(5, PoseFrame.builder()
                .timestampSec(repNumber * 3.0).repNumber(repNumber).syncRate(syncRate).smoothedKneeAngle(90)
                .jointCoordinates("[{\"index\":11,\"x\":0.5,\"y\":0.5,\"z\":0.0,\"visibility\":1.0}]").build()));
    }

    /** 점수는 일부러 틀린 값을 준다 — 서버는 저장된 반복으로 다시 계산한다(#75). */
    private void aiCompletes(long sessionId, int totalReps) {
        sessionService.completeSession(SessionCompletion.builder().sessionId(sessionId).totalReps(totalReps)
                .avgSyncRate(1).maxSyncRate(1).minSyncRate(1).build());
    }

    private void sweepTimeouts() {
        AopTestUtils.<SessionTimeoutScheduler>getUltimateTargetObject(timeoutScheduler).checkAndTimeoutSessions();
    }

    private String statusOf(long sessionId) {
        return jdbc.queryForObject("SELECT status FROM exercise_sessions WHERE id = ?", String.class, sessionId);
    }

    // ── HTTP ────────────────────────────────────────────────────────

    private static MockHttpServletRequestBuilder as(String token, MockHttpServletRequestBuilder request) {
        return request.header("Authorization", "Bearer " + token);
    }

    private static MockHttpServletRequestBuilder json(String token, MockHttpServletRequestBuilder request, String body) {
        return as(token, request).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static String body(ResultActions result) throws Exception {
        return result.andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    }
}
