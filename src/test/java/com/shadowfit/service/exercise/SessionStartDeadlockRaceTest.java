package com.shadowfit.service.exercise;

import com.shadowfit.dto.exercises.VideoRequestDto;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.model.exercise.Category;
import com.shadowfit.model.exercise.Exercise;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.SelectedPersona;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.repository.exercise.CategoryRepository;
import com.shadowfit.repository.exercise.ExercisesRepository;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.service.recommendation.RecommendationService;
import com.shadowfit.support.MySqlContainerSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;

/**
 * 서로 다른 회원이 동시에 운동을 시작해도 교착이 나지 않는가 — 실 MySQL (#1238).
 *
 * <p><b>무엇이 났나 (2026-12-24, 시험용 EC2).</b> 회원 15명이 동시에 시작하자 1건만 성공하고 14건이 500(MySQL 1213)이었다.
 * {@code createSession} 의 활성 세션 확인은 잠그는 읽기인데, 찾는 행이 없으면 REPEATABLE READ 는 인덱스의 «빈 구간» 을 잠근다.
 * 여러 회원이 같은 구간을 공유 잠금으로 함께 쥔 채 서로 그 구간에 INSERT 하려다 순환 대기가 된다.
 *
 * <p><b>타이밍에 맡기지 않는다.</b> 확인과 INSERT 사이에 있는 추천 조회에 장벽을 둬서, 모두가 확인을 마친 뒤에만 INSERT 하게 한다.
 * 진입점은 실제와 같은 {@code startAnalysis} 다 — 격리 수준은 바깥 트랜잭션이 정하기 때문이다.
 *
 * <p>같은 회원의 중복 시작은 {@code SessionStartSnapshotRaceTest} 와 아래 마지막 테스트가 지킨다.
 */
@SpringBootTest
@ActiveProfiles("race")
@DisplayName("세션 시작 경합 — 서로 다른 회원의 동시 시작이 교착되지 않는가")
class SessionStartDeadlockRaceTest extends MySqlContainerSupport {

    private static final int MEMBERS = 5;
    private static final String EMAIL_LIKE = "start-deadlock-%@test.local";

    @MockitoSpyBean private ExerciseAnalysisService analysisService;
    @MockitoSpyBean private RecommendationService recommendationService;
    @Autowired private MemberRepository memberRepository;
    @Autowired private ExercisesRepository exercisesRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private JdbcTemplate jdbc;

    private Long exerciseId;

    @BeforeEach
    void setUp() {
        tearDown();
        Category category = categoryRepository.saveAndFlush(Category.builder().name("START_DEADLOCK").build());
        exerciseId = exercisesRepository.saveAndFlush(Exercise.builder()
                .name("동시시작교착")
                .category(category)
                .expectedDurationMinutes(15)
                .analysisSupported(true)
                .build()).getId();
        // AI 가 없는 환경이라 그대로 두면 커밋 직후 세션이 FAILED 로 바뀌어 «중복 시작» 판정이 흔들린다.
        // 프록시를 거치면 @Async 로 나가 버리므로 안쪽 객체에 건다.
        ExerciseAnalysisService target = AopTestUtils.getUltimateTargetObject(analysisService);
        doNothing().when(target).sendAnalysisRequestToFastApi(any(), any(), any(), any(), any(), any(), any());
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE s FROM exercise_sessions s JOIN users u ON u.id = s.member_id WHERE u.email LIKE ?", EMAIL_LIKE);
        jdbc.update("DELETE FROM users WHERE email LIKE ?", EMAIL_LIKE);
        jdbc.update("DELETE FROM exercises WHERE name = '동시시작교착'");
        jdbc.update("DELETE FROM categories WHERE name = 'START_DEADLOCK'");
    }

    @ParameterizedTest(name = "앞선 회원의 끝난 세션이 있나 = {0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("모두가 확인을 마친 뒤 함께 INSERT 해도 전원 성공한다")
    void differentMembersStartTogether(boolean withHistory) throws Exception {
        if (withHistory) {
            Long old = member("old");
            jdbc.update("INSERT INTO exercise_sessions (member_id, exercise_id, start_time, end_time, status, session_nonce, squat_depth_mode)"
                    + " VALUES (?, ?, NOW() - INTERVAL 1 DAY, NOW() - INTERVAL 1 DAY, 'COMPLETED', 'n', 'FULL')", old, exerciseId);
        }
        List<Long> members = new ArrayList<>();
        for (int i = 0; i < MEMBERS; i++) members.add(member("new" + i));

        CyclicBarrier checked = new CyclicBarrier(MEMBERS);
        RecommendationService target = AopTestUtils.getUltimateTargetObject(recommendationService);
        doAnswer(call -> {
            Object result = call.callRealMethod();
            checked.await(30, TimeUnit.SECONDS);
            return result;
        }).when(target).getNextSessionRecommendation(anyLong(), anyLong());

        List<Throwable> failures = startAll(members);

        assertThat(failures).as("교착으로 실패한 시작").isEmpty();
        assertThat(sessionCount()).isEqualTo(MEMBERS + (withHistory ? 1 : 0));
    }

    @Test
    @DisplayName("같은 회원이 동시에 두 번 시작하면 하나만 성공하고 나머지는 409")
    void sameMemberStillGetsOnlyOne() throws Exception {
        Long memberId = member("same");

        List<Throwable> failures = startAll(List.of(memberId, memberId));

        assertThat(failures).singleElement().isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.SESSION_ALREADY_IN_PROGRESS));
        assertThat(sessionCount()).isEqualTo(1);
    }

    private List<Throwable> startAll(List<Long> memberIds) throws Exception {
        VideoRequestDto dto = VideoRequestDto.builder().exerciseId(exerciseId).build();
        CyclicBarrier gate = new CyclicBarrier(memberIds.size());
        List<CompletableFuture<Void>> runs = new ArrayList<>();
        for (Long id : memberIds) {
            CompletableFuture<Void> f = new CompletableFuture<>();
            Thread.ofPlatform().daemon().start(() -> {
                try {
                    gate.await(30, TimeUnit.SECONDS);
                    analysisService.startAnalysis(dto, id);
                    f.complete(null);
                } catch (Throwable t) {
                    f.completeExceptionally(t);
                }
            });
            runs.add(f);
        }
        List<Throwable> failures = new ArrayList<>();
        for (CompletableFuture<Void> f : runs) {
            try {
                f.get(60, TimeUnit.SECONDS);
            } catch (ExecutionException e) {
                failures.add(e.getCause());
            }
        }
        return failures;
    }

    private Long member(String key) {
        return memberRepository.saveAndFlush(Member.builder()
                .email(EMAIL_LIKE.replace("%", key))
                .username("dl" + key)
                .password("x")
                .selectedPersona(SelectedPersona.BEGINNER)
                .role(UserRole.USER)
                .build()).getId();
    }

    private int sessionCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM exercise_sessions s JOIN users u ON u.id = s.member_id WHERE u.email LIKE ?",
                Integer.class, EMAIL_LIKE);
    }
}
