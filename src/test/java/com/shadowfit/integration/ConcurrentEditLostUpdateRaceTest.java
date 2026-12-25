package com.shadowfit.integration;

import com.shadowfit.dto.admin.ExerciseUpdateDto;
import com.shadowfit.dto.admin.ThresholdUpdateDto;
import com.shadowfit.dto.onboarding.OnboardingRequestDto;
import com.shadowfit.dto.preference.TtsPreferenceUpdateDto;
import com.shadowfit.grpc.PoseDataRequest;
import com.shadowfit.model.exercise.Category;
import com.shadowfit.model.exercise.Exercise;
import com.shadowfit.model.exercise.ReferenceExtractionStatus;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.SelectedPersona;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.model.member.WorkoutLevel;
import com.shadowfit.repository.exercise.CategoryRepository;
import com.shadowfit.repository.exercise.ExercisesRepository;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.service.exercise.AdminExerciseService;
import com.shadowfit.service.exercise.PoseDataService;
import com.shadowfit.service.member.OnboardingService;
import com.shadowfit.service.member.PreferenceService;
import com.shadowfit.support.MySqlContainerSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 같은 행의 서로 다른 필드를 두 트랜잭션이 고쳐도 둘 다 남는가 — 실 MySQL.
 *
 * <p>Hibernate 는 기본으로 바뀐 필드만이 아니라 모든 컬럼을 UPDATE 한다. 그래서 나중에 커밋한 쪽이 자기가 읽어 둔
 * 옛 값으로 상대의 변경을 되돌릴 수 있다. 타이밍에 맡기지 않는다: 앞 트랜잭션이 UPDATE 까지 하고 커밋하지 않은 동안
 * 뒤 트랜잭션이 그 행의 잠금을 기다리는 것을 확인한 뒤에 커밋한다.
 */
@SpringBootTest
@ActiveProfiles("race")
@DisplayName("동시 수정 — 서로 다른 필드를 고치면 둘 다 남는가")
class ConcurrentEditLostUpdateRaceTest extends MySqlContainerSupport {

    private static final String EMAIL = "lost-update@test.local";
    private static final String CATEGORY = "LOST_UPDATE";

    @Autowired private AdminExerciseService adminExerciseService;
    @Autowired private PoseDataService poseDataService;
    @Autowired private PreferenceService preferenceService;
    @Autowired private OnboardingService onboardingService;
    @Autowired private ExercisesRepository exercisesRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private MemberRepository memberRepository;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private JdbcTemplate jdbc;

    private Long exerciseId;

    @BeforeEach
    void setUp() {
        tearDown();
        Category category = categoryRepository.saveAndFlush(Category.builder().name(CATEGORY).build());
        Exercise exercise = Exercise.builder().name("수정 전").category(category).build();
        exercise.markReferenceExtracting();
        exerciseId = exercisesRepository.saveAndFlush(exercise).getId();
        memberRepository.saveAndFlush(Member.builder()
                .email(EMAIL).username("lostupdate").password("x")
                .selectedPersona(SelectedPersona.BEGINNER).role(UserRole.USER).build());
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM users WHERE email = ?", EMAIL);
        jdbc.update("DELETE e FROM exercises e JOIN categories c ON c.id = e.category_id WHERE c.name = ?", CATEGORY);
        jdbc.update("DELETE FROM categories WHERE name = ?", CATEGORY);
    }

    @Test
    @DisplayName("AI 가 기준 좌표를 등록하는 동안 관리자가 이름을 고쳐도 READY 가 EXTRACTING 으로 돌아가지 않는다")
    void adminEditKeepsExtractionResult() throws Exception {
        overlap("exercises",
                () -> poseDataService.saveReferencePoses(exerciseId, onePose(), null),
                () -> adminExerciseService.updateExercise(exerciseId,
                        new ExerciseUpdateDto("수정 후", null, null, null, null, null, null)));

        Exercise saved = exercisesRepository.findById(exerciseId).orElseThrow();
        assertThat(saved.getReferenceExtractionStatus()).isEqualTo(ReferenceExtractionStatus.READY);
        assertThat(saved.getName()).isEqualTo("수정 후");
    }

    @Test
    @DisplayName("관리자가 판정 기준을 고치는 동안 AI 가 기준 좌표를 등록해도 고친 기준이 남는다")
    void extractionResultKeepsAdminEdit() throws Exception {
        overlap("exercises",
                () -> adminExerciseService.updateThresholds(exerciseId,
                        new ThresholdUpdateDto(new BigDecimal("90"), new BigDecimal("70"))),
                () -> poseDataService.saveReferencePoses(exerciseId, onePose(), null));

        Exercise saved = exercisesRepository.findById(exerciseId).orElseThrow();
        assertThat(saved.getSyncGoodThreshold()).isEqualByComparingTo("90");
        assertThat(saved.getSyncWarnThreshold()).isEqualByComparingTo("70");
        assertThat(saved.getReferenceExtractionStatus()).isEqualTo(ReferenceExtractionStatus.READY);
    }

    @Test
    @DisplayName("음성 설정과 온보딩을 동시에 저장해도 둘 다 남는다")
    void memberSettingsKeepEachOther() throws Exception {
        overlap("users",
                () -> preferenceService.updateTtsPreferences(EMAIL, new TtsPreferenceUpdateDto(false, new BigDecimal("1.5"))),
                () -> onboardingService.updateOnboarding(EMAIL,
                        OnboardingRequestDto.builder().workoutLevel(WorkoutLevel.values()[0]).build()));

        Member saved = memberRepository.findByEmail(EMAIL).orElseThrow();
        assertThat(saved.getTtsEnabled()).isFalse();
        assertThat(saved.getTtsSpeed()).isEqualByComparingTo("1.5");
        assertThat(saved.getWorkoutLevel()).isEqualTo(WorkoutLevel.values()[0]);
    }

    /** {@code first} 가 UPDATE 하고 커밋하기 전에 {@code second} 를 시작해, 잠금을 기다리는 것을 본 뒤 커밋한다. */
    private void overlap(String table, Runnable first, Runnable second) throws Exception {
        CompletableFuture<Void> waiting = new TransactionTemplate(transactionManager).execute(tx -> {
            first.run();
            tx.flush();
            CompletableFuture<Void> f = CompletableFuture.runAsync(second);
            awaitLockWait(table);
            return f;
        });
        waiting.get(30, TimeUnit.SECONDS);
    }

    /** 조회에 PROCESS 권한이 필요해 root 로 붙는다. */
    private void awaitLockWait(String table) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        try (Connection root = DriverManager.getConnection(MYSQL.getJdbcUrl(), "root", MYSQL.getPassword());
             PreparedStatement ps = root.prepareStatement(
                     "SELECT COUNT(*) FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks l"
                             + " ON l.ENGINE_LOCK_ID = w.REQUESTING_ENGINE_LOCK_ID WHERE l.OBJECT_NAME = ?")) {
            ps.setString(1, table);
            while (System.nanoTime() < deadline) {
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    if (rs.getInt(1) > 0) return;
                }
                Thread.sleep(20);
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        throw new IllegalStateException(table + " 행 잠금을 기다리는 트랜잭션이 없다");
    }

    private static List<PoseDataRequest> onePose() {
        return List.of(PoseDataRequest.newBuilder().setTimestampSec(0.1).setJointCoordinates("[]").build());
    }
}
