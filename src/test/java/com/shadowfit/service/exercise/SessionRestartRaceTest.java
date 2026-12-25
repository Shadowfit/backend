package com.shadowfit.service.exercise;

import com.shadowfit.dto.exercises.VideoRequestDto;
import com.shadowfit.service.exercise.ExerciseAnalysisService.StartedSession;
import com.shadowfit.model.exercise.Category;
import com.shadowfit.model.exercise.Exercise;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.SelectedPersona;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.repository.exercise.CategoryRepository;
import com.shadowfit.repository.exercise.ExercisesRepository;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.support.MySqlContainerSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * 직전 세션이 FAILED 로 바뀌는 순간에 같은 회원이 새로 시작해도 500 이 나지 않는가 — 실 MySQL.
 *
 * <p>두 트랜잭션이 세션 인덱스와 회원 행을 반대 순서로 잠가 교착이 난다({@link SessionStarter} 주석).
 * 타이밍에 맡기지 않는다: 실패 처리 쪽이 세션 인덱스를 먼저 잡고, 시작이 그 잠금을 기다리는 것을 확인한 뒤에 UPDATE 한다.
 */
@SpringBootTest
@ActiveProfiles("race")
@DisplayName("세션 재시작 경합 — 직전 세션의 실패 처리와 겹쳐도 시작되는가")
class SessionRestartRaceTest extends MySqlContainerSupport {

    private static final String EMAIL = "restart-deadlock@test.local";

    @MockitoSpyBean private ExerciseAnalysisService analysisService;
    @Autowired private SessionStarter sessionStarter;
    @Autowired private SessionService sessionService;
    @Autowired private MemberRepository memberRepository;
    @Autowired private ExercisesRepository exercisesRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private JdbcTemplate jdbc;

    private ExerciseAnalysisService target;
    private Long exerciseId;
    private Long memberId;

    @BeforeEach
    void setUp() {
        tearDown();
        Category category = categoryRepository.saveAndFlush(Category.builder().name("RESTART_DEADLOCK").build());
        exerciseId = exercisesRepository.saveAndFlush(Exercise.builder()
                .name("재시작교착").category(category).expectedDurationMinutes(15).analysisSupported(true).build()).getId();
        memberId = memberRepository.saveAndFlush(Member.builder()
                .email(EMAIL).username("restartdl").password("x")
                .selectedPersona(SelectedPersona.BEGINNER).role(UserRole.USER).build()).getId();
        target = AopTestUtils.getUltimateTargetObject(analysisService);
        doNothing().when(target).sendAnalysisRequestToFastApi(any(), any(), any(), any(), any(), any(), any());
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE o FROM outbox_events o JOIN exercise_sessions s ON s.id = o.aggregate_id JOIN users u ON u.id = s.member_id WHERE u.email = ?", EMAIL);
        jdbc.update("DELETE s FROM exercise_sessions s JOIN users u ON u.id = s.member_id WHERE u.email = ?", EMAIL);
        jdbc.update("DELETE FROM users WHERE email = ?", EMAIL);
        jdbc.update("DELETE FROM exercises WHERE name = '재시작교착'");
        jdbc.update("DELETE FROM categories WHERE name = 'RESTART_DEADLOCK'");
    }

    @Test
    @DisplayName("교착으로 되돌려져도 다시 시도해 새 세션이 하나 생긴다")
    void startsWhilePreviousSessionIsFailing() throws Exception {
        VideoRequestDto dto = VideoRequestDto.builder().exerciseId(exerciseId).build();
        Long previous = sessionStarter.start(dto, memberId).sessionId();

        CompletableFuture<StartedSession> restart = new TransactionTemplate(transactionManager).execute(tx -> {
            // 시작의 활성 세션 확인은 두 인덱스 중 어느 쪽으로도 읽을 수 있다. 한쪽만 잠그면 다른 쪽을 고른 날은 기다리지 않고
            // «이미 진행 중» 으로 끝나 이 시험이 뜻을 잃으므로 둘 다 잠근다.
            for (String index : List.of("idx_session_member_status_start", "idx_session_member_exercise_status_start")) {
                jdbc.queryForList("SELECT id FROM exercise_sessions FORCE INDEX (" + index + ")"
                        + " WHERE member_id = ? AND status = 'IN_PROGRESS' FOR UPDATE", memberId);
            }
            CompletableFuture<StartedSession> f = CompletableFuture.supplyAsync(() -> sessionStarter.start(dto, memberId));
            awaitLockWait(f);
            assertThat(sessionService.markAsFailedIfStillInProgress(previous, LocalDateTime.now(), true)).isTrue();
            return f;
        });

        Long next = restart.get(30, TimeUnit.SECONDS).sessionId();

        // 첫 세션 1번 + 재시작 2번(교착으로 되돌려진 것 포함). 2번이면 교착이 아예 안 난 것이라 이 시험이 뜻을 잃는다.
        verify(target, times(3)).startAnalysis(any(), any());
        assertThat(status(previous)).isEqualTo("FAILED");
        assertThat(status(next)).isEqualTo("IN_PROGRESS");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM exercise_sessions WHERE member_id = ?", Integer.class, memberId))
                .isEqualTo(2);
    }

    /** 시작 트랜잭션이 세션 인덱스 잠금을 기다릴 때까지. 조회에 PROCESS 권한이 필요해 root 로 붙는다. */
    private void awaitLockWait(CompletableFuture<?> start) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        try (Connection root = DriverManager.getConnection(MYSQL.getJdbcUrl(), "root", MYSQL.getPassword())) {
            while (System.nanoTime() < deadline) {
                try (ResultSet rs = root.createStatement().executeQuery(
                        "SELECT COUNT(*) FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks l"
                                + " ON l.ENGINE_LOCK_ID = w.REQUESTING_ENGINE_LOCK_ID WHERE l.OBJECT_NAME = 'exercise_sessions'")) {
                    rs.next();
                    if (rs.getInt(1) > 0) return;
                }
                if (start.isDone()) start.join();   // 기다리지 않고 끝났으면 그 이유(예외)를 그대로 드러낸다
                Thread.sleep(20);
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        throw new IllegalStateException("시작이 세션 인덱스 잠금을 기다리지 않는다");
    }

    private String status(Long sessionId) {
        return jdbc.queryForObject("SELECT status FROM exercise_sessions WHERE id = ?", String.class, sessionId);
    }
}
