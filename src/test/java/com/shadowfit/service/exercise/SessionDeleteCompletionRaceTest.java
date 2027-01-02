package com.shadowfit.service.exercise;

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
import com.shadowfit.service.exercise.callback.SessionCompletion;
import com.shadowfit.service.report.DailyLogService;
import com.shadowfit.support.MySqlContainerSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;

/**
 * 같은 날의 세션 하나를 지우는 동안 다른 세션이 완료될 때 — 교착이 없고 하루 합계가 남은 세션과 맞는다.
 *
 * <p>완료는 세션 행 → 일지 행, 삭제는 일지 행 → (합계 서브쿼리가 읽는) 세션 구간 순서로 닿는다.
 * {@code REPEATABLE READ} 면 그 서브쿼리가 읽은 행까지 잠가 서로 기다린다. H2 에는 이 잠금이 없어 실 MySQL 로 본다.
 */
@SpringBootTest(properties = {"scheduling.enabled=false", "spring.grpc.server.enabled=false"})
@ActiveProfiles("race")
@DisplayName("세션 삭제와 다른 세션의 완료가 겹칠 때 (실 MySQL)")
class SessionDeleteCompletionRaceTest extends MySqlContainerSupport {

    private static final int COMPLETED_MINUTES = 20;

    @MockitoSpyBean private DailyLogService dailyLogService;
    @Autowired private SessionService sessionService;
    @Autowired private MemberRepository memberRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private ExercisesRepository exercisesRepository;
    @Autowired private SessionRepository sessionRepository;
    @Autowired private JdbcTemplate jdbcTemplate;

    private final LocalDate day = LocalDate.now().minusDays(1);
    private final ExecutorService pool = Executors.newFixedThreadPool(2);
    private Member member;
    private Category category;
    private Exercise exercise;

    @BeforeEach
    void setUp() {
        member = memberRepository.saveAndFlush(Member.builder().email("delete-race@test.local").username("delete-race")
                .password("x").selectedPersona(SelectedPersona.BEGINNER).role(UserRole.USER).build());
        category = categoryRepository.saveAndFlush(Category.builder().name("DELETE_RACE").build());
        exercise = exercisesRepository.saveAndFlush(Exercise.builder().name("delete-race-squat").category(category)
                .expectedDurationMinutes(15).build());
    }

    @AfterEach
    void tearDown() throws InterruptedException {
        pool.shutdownNow();
        pool.awaitTermination(10, TimeUnit.SECONDS);
        jdbcTemplate.update("DELETE FROM users WHERE id = ?", member.getId());
        jdbcTemplate.update("DELETE FROM exercises WHERE id = ?", exercise.getId());
        jdbcTemplate.update("DELETE FROM categories WHERE id = ?", category.getId());
    }

    @ParameterizedTest(name = "완료가 일지를 쓴 뒤에 멈춤 = {0}")
    @ValueSource(booleans = {false, true})
    void deleteWhileAnotherSessionCompletes(boolean pauseAfterDailyLog) throws Exception {
        Long deleted = session(9, 10, Status.COMPLETED);
        Long completing = session(10, COMPLETED_MINUTES, Status.IN_PROGRESS);
        dailyLogService.accumulateStats(member.getId(), day, 10, BigDecimal.ZERO);

        CountDownLatch paused = new CountDownLatch(1);
        CountDownLatch deleteDone = new CountDownLatch(1);
        doAnswer(call -> {
            if (pauseAfterDailyLog) {
                call.callRealMethod();
            }
            paused.countDown();
            // 삭제가 끝나면 바로, 잠금을 기다리고 있으면 2초 뒤에 이어 간다.
            deleteDone.await(2, TimeUnit.SECONDS);
            return pauseAfterDailyLog ? null : call.callRealMethod();
        }).when(dailyLogService).accumulateStats(anyLong(), any(), eq(COMPLETED_MINUTES), any());

        Future<?> completion = pool.submit(() -> sessionService.completeSession(SessionCompletion.builder()
                .sessionId(completing).totalReps(2).avgSyncRate(80.0).maxSyncRate(80).minSyncRate(80).build()));
        assertThat(paused.await(10, TimeUnit.SECONDS)).as("완료가 일지까지 와야 한다").isTrue();
        Future<?> deletion = pool.submit(() -> {
            try {
                sessionService.deleteSession(deleted, member.getId());
            } finally {
                deleteDone.countDown();
            }
        });

        completion.get(20, TimeUnit.SECONDS);
        deletion.get(20, TimeUnit.SECONDS);

        assertThat(sessionRepository.existsById(deleted)).isFalse();
        assertThat(sessionRepository.findById(completing).orElseThrow().getStatus()).isEqualTo(Status.COMPLETED);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT total_exercise_time FROM daily_logs WHERE member_id = ? AND log_date = ?",
                Integer.class, member.getId(), day)).isEqualTo(COMPLETED_MINUTES);
    }

    private Long session(int hour, int minutes, Status status) {
        LocalDateTime start = day.atTime(hour, 0);
        return sessionRepository.saveAndFlush(Session.builder().member(member).exercise(exercise)
                .referenceSource("https://youtu.be/dummy").startTime(start).endTime(start.plusMinutes(minutes))
                .status(status).totalReps(status == Status.COMPLETED ? 5 : 0).difficultyLevel(1).build()).getId();
    }
}
