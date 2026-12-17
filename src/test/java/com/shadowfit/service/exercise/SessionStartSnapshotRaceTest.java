package com.shadowfit.service.exercise;

import com.shadowfit.dto.exercises.VideoRequestDto;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.support.MySqlContainerSupport;
import com.shadowfit.model.exercise.Category;
import com.shadowfit.model.exercise.Exercise;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.SelectedPersona;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.repository.exercise.CategoryRepository;
import com.shadowfit.repository.exercise.ExercisesRepository;
import com.shadowfit.repository.member.MemberRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 회원당 활성 세션 1개 제약이 «바깥 트랜잭션이 먼저 읽은» 경우에도 지켜지는가 — 실 MySQL(REPEATABLE READ).
 *
 * <p><b>무엇이 뚫렸나 (2026-12-17, infra/k8s-lab 3단계 실험 2).</b> 같은 회원으로 세션 시작을 동시에 두 번 보내면
 * 서버가 하나여도 5/5 회 세션이 2개 생겼다. {@code createSession} 은 회원 행을 {@code FOR UPDATE} 로 잠그고
 * 확인하지만, 실제 진입점 {@code ExerciseAnalysisService.startAnalysis} 는 {@code @Transactional} 안에서 먼저
 * {@code memberRepository.findById}(잠그지 않는 읽기)를 한다. MySQL REPEATABLE READ 는 트랜잭션의 첫 «잠그지 않는 읽기»
 * 에서 스냅숏을 고정하므로, 잠금을 기다렸다 얻은 뒤의 활성 세션 확인(잠그지 않는 읽기)도 그 옛 스냅숏을 봐서 먼저 커밋된
 * 세션을 못 본다. 잠금은 순서를 줄 세웠지만 «무엇이 보이나» 는 못 바꿨다.
 *
 * <p><b>재현을 타이밍에 맡기지 않는다.</b> 트랜잭션 A 가 회원을 읽어 스냅숏을 고정한 «뒤에» B 가 세션을 만들어 커밋하고,
 * 그다음 A 가 {@code createSession} 을 부르게 래치로 순서를 박는다 — 동시 요청에서 실제로 일어나는 순서 그대로다.
 * A 의 바깥 모양({@code @Transactional} 안에서 {@code findById} → {@code createSession})은 {@code startAnalysis} 와 같다.
 *
 * <p>H2 로는 안 된다 — 스냅숏 의미가 MySQL InnoDB 와 다르다. 기존 {@code SessionCreateConcurrencyTest}(H2, 바깥 트랜잭션
 * 없이 {@code createSession} 직접 호출)가 이 버그를 못 잡은 이유다.
 */
@SpringBootTest
@ActiveProfiles("race")
@DisplayName("세션 시작 경합 — 바깥 트랜잭션이 먼저 읽어 스냅숏이 고정돼도 활성 세션 1개를 지키는가")
class SessionStartSnapshotRaceTest extends MySqlContainerSupport {

    private static final String EMAIL = "snapshot-race@test.local";

    @Autowired private SessionService sessionService;
    @Autowired private MemberRepository memberRepository;
    @Autowired private TransactionTemplate transactionTemplate;
    @Autowired private ExercisesRepository exercisesRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private JdbcTemplate jdbc;

    private Long memberId;
    private Long exerciseId;

    @BeforeEach
    void setUp() {
        tearDown();
        Category category = categoryRepository.saveAndFlush(Category.builder().name("SNAPSHOT_RACE").build());
        exerciseId = exercisesRepository.saveAndFlush(Exercise.builder()
                .name("스냅숏경합")
                .category(category)
                .expectedDurationMinutes(15)
                .analysisSupported(true)   // 기본값 false 면 createSession 이 W007 로 먼저 막는다
                .build()).getId();
        memberId = memberRepository.saveAndFlush(Member.builder()
                .email(EMAIL)
                .username("snapshotrace")
                .password("x")
                .selectedPersona(SelectedPersona.BEGINNER)
                .role(UserRole.USER)
                .build()).getId();
    }

    @AfterEach
    void tearDown() {
        // 스레드 경계라 @Transactional 롤백을 못 쓴다 — 남긴 것은 직접 지운다.
        jdbc.update("DELETE s FROM exercise_sessions s JOIN users u ON u.id = s.member_id WHERE u.email = ?", EMAIL);
        jdbc.update("DELETE FROM users WHERE email = ?", EMAIL);
        jdbc.update("DELETE FROM exercises WHERE name = '스냅숏경합'");
        jdbc.update("DELETE FROM categories WHERE name = 'SNAPSHOT_RACE'");
    }

    @Test
    @DisplayName("A 가 회원을 읽은 뒤 B 가 세션을 커밋하면, A 의 createSession 은 409(SESSION_ALREADY_IN_PROGRESS)")
    void outerSnapshotDoesNotHideCommittedSession() throws Exception {
        VideoRequestDto dto = VideoRequestDto.builder().exerciseId(exerciseId).build();
        CountDownLatch snapshotTaken = new CountDownLatch(1);
        CountDownLatch otherCommitted = new CountDownLatch(1);

        // A — startAnalysis 와 같은 모양: 트랜잭션 안에서 회원을 먼저 읽고(스냅숏 고정) 나서 createSession.
        CompletableFuture<Void> a = CompletableFuture.runAsync(() -> transactionTemplate.executeWithoutResult(tx -> {
            memberRepository.findById(memberId).orElseThrow();
            snapshotTaken.countDown();
            await(otherCommitted);
            sessionService.createSession(dto, memberId, "");
        }));

        // B — A 의 스냅숏이 고정된 «뒤에» 세션을 만들어 커밋한다.
        await(snapshotTaken);
        sessionService.createSession(dto, memberId, "");
        otherCommitted.countDown();

        assertThatThrownBy(() -> a.get(30, TimeUnit.SECONDS))
                .hasCauseInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e.getCause()).getErrorCode())
                        .isEqualTo(ErrorCode.SESSION_ALREADY_IN_PROGRESS));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM exercise_sessions WHERE member_id = ?", Integer.class, memberId))
                .as("세션은 B 의 것 하나뿐이어야 한다").isEqualTo(1);
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) throw new IllegalStateException("래치 대기 시간 초과");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
