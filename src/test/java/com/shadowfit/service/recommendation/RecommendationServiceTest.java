package com.shadowfit.service.recommendation;

import com.shadowfit.dto.recommendation.NextSessionRecommendationResponseDto;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.model.exercise.Session;
import com.shadowfit.model.exercise.Status;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.SelectedPersona;
import com.shadowfit.model.member.WorkoutLevel;
import com.shadowfit.repository.exercise.SessionRepository;
import com.shadowfit.repository.member.MemberRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@DisplayName("RecommendationService 테스트")
class RecommendationServiceTest {

    @Mock private SessionRepository sessionRepository;
    @Mock private MemberRepository memberRepository;
    private RecommendationService service;

    private static final Long MEMBER_ID = 1L;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        service = new RecommendationService(sessionRepository, memberRepository,
                Clock.fixed(NOW.atZone(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault()));
    }

    @Test
    @DisplayName("회원이 없으면 USER_NOT_FOUND")
    void memberNotFound_throws() {
        when(memberRepository.findById(MEMBER_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getNextSessionRecommendation(MEMBER_ID))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.USER_NOT_FOUND);
    }

    @Test
    @DisplayName("콜드스타트 — 완료 세션이 없으면 workoutLevel 기반 시작 level을 그대로 쓴다")
    void coldStart_usesWorkoutLevelBaseline() {
        Member member = memberWith(WorkoutLevel.INTERMEDIATE, SelectedPersona.BEGINNER);
        when(memberRepository.findById(MEMBER_ID)).thenReturn(Optional.of(member));
        when(sessionRepository.findByMemberIdAndExerciseIdAndStatusAndAvgSyncRateIsNotNullOrderByStartTimeDesc(
                eq(MEMBER_ID), anyLong(), eq(Status.COMPLETED), any())).thenReturn(List.of());

        NextSessionRecommendationResponseDto result = service.getNextSessionRecommendation(MEMBER_ID);

        // INTERMEDIATE → level 5. persona=BEGINNER → baseReps 10, baseSyncRate 60.
        assertThat(result.difficultyLevel()).isEqualTo(5);
        assertThat(result.targetReps()).isEqualTo(10 + (5 - 1) * 2); // 18
        assertThat(result.targetSyncRate()).isEqualByComparingTo("68.0"); // 60 + (5-1)*2
        assertThat(result.restTimeSec()).isEqualTo(90 - (5 - 1) * 5); // 70
        assertThat(result.reason()).contains("아직 측정된 운동 기록이 없어");
    }

    @Test
    @DisplayName("콜드스타트 — workoutLevel이 null(온보딩 전)이면 최저 level 1")
    void coldStart_nullWorkoutLevel_usesMinLevel() {
        Member member = memberWith(null, SelectedPersona.BEGINNER);
        when(memberRepository.findById(MEMBER_ID)).thenReturn(Optional.of(member));
        when(sessionRepository.findByMemberIdAndExerciseIdAndStatusAndAvgSyncRateIsNotNullOrderByStartTimeDesc(
                eq(MEMBER_ID), anyLong(), eq(Status.COMPLETED), any())).thenReturn(List.of());

        NextSessionRecommendationResponseDto result = service.getNextSessionRecommendation(MEMBER_ID);

        assertThat(result.difficultyLevel()).isEqualTo(1);
    }

    @Test
    @DisplayName("처음 고른 수준이 아니라 직전 난이도에서 올린다 — 입문도 3번씩 잘하면 10까지 간다")
    void climbsFromLastLevel() {
        for (int level = 1; level < 10; level++) {
            int reps = 10 + (level - 1) * 2;
            var result = recommend(WorkoutLevel.STARTER, null, at(level, "90", reps), at(level, "85", reps), at(level, "85", reps));
            assertThat(result.difficultyLevel()).isEqualTo(level + 1);
            assertThat(result.reason()).contains("올립니다");
        }
        assertThat(recommend(WorkoutLevel.STARTER, null, at(10, "99", 28), at(10, "99", 28), at(10, "99", 28)).difficultyLevel()).isEqualTo(10);
    }

    @Test
    @DisplayName("올라간 직후에는 옛 난이도의 점수로 또 올리지 않는다")
    void doesNotClimbOnOldScores() {
        var result = recommend(WorkoutLevel.STARTER, null, at(2, "90", 12), at(1, "95", 10), at(1, "95", 10));
        assertThat(result.difficultyLevel()).isEqualTo(2);
        assertThat(result.reason()).contains("난이도 2로 1번").contains("3번 채우면");
    }

    @Test
    @DisplayName("점수가 좋아도 목표 횟수를 못 채운 적이 있으면 올리지 않는다")
    void needsTargetReps() {
        var result = recommend(WorkoutLevel.STARTER, null, at(1, "95", 10), at(1, "95", 9), at(1, "95", 10));
        assertThat(result.difficultyLevel()).isEqualTo(1);
        assertThat(result.reason()).contains("매번 10회를 채우면");
    }

    @Test
    @DisplayName("같은 난이도에서 두 번 이어 60% 미만이면 내리고, 1 아래로는 안 내린다")
    void stepsDown() {
        assertThat(recommend(WorkoutLevel.EXPERT, null, at(4, "59.99", 16), at(4, "59.99", 16), at(4, "90", 16)).difficultyLevel()).isEqualTo(3);
        var lowest = recommend(WorkoutLevel.STARTER, null, at(1, "40", 10), at(1, "40", 10));
        assertThat(lowest.difficultyLevel()).isEqualTo(1);
        assertThat(lowest.reason()).contains("폼 안정이 우선").contains("유지");
    }

    @Test
    @DisplayName("한 번만 60% 미만이면 유지하고 지켜본다 — 난이도가 막 바뀌었어도, 떨어져서 두 번이어도")
    void oneLowScoreKeepsLevel() {
        var result = recommend(WorkoutLevel.EXPERT, null, at(6, "15", 20), at(5, "50", 18), at(5, "90", 18));
        assertThat(result.difficultyLevel()).isEqualTo(6);
        assertThat(result.reason()).contains("한 번 더 지켜봅니다");
        assertThat(recommend(WorkoutLevel.EXPERT, null, at(6, "15", 20), at(6, "90", 20), at(6, "15", 20)).difficultyLevel()).isEqualTo(6);
    }

    @Test
    @DisplayName("세 번 모두 목표의 80%를 못 채우면 점수가 좋아도 내린다")
    void stepsDownWhenRepsFallShort() {
        var result = recommend(WorkoutLevel.EXPERT, null, short7(17), short7(17), short7(17)); // 목표 22, 80% = 17.6
        assertThat(result.difficultyLevel()).isEqualTo(6);
        assertThat(result.reason()).contains("목표 횟수에 많이 모자람");
        assertThat(recommend(WorkoutLevel.EXPERT, null, short7(17), short7(18), short7(17)).difficultyLevel()).isEqualTo(7);
        assertThat(recommend(WorkoutLevel.EXPERT, null, short7(17), short7(17)).difficultyLevel()).isEqualTo(7);
        assertThat(recommend(WorkoutLevel.EXPERT, null, short7(17), short7(null), short7(17)).difficultyLevel()).isEqualTo(7);
    }

    @Test
    @DisplayName("스스로 낮춰 잡은 목표를 채운 사람은 모자란 것으로 보지 않는다")
    void ownLowerTargetIsNotShort() {
        // at() 의 목표는 10회. 난이도 7 의 추천은 22회다.
        assertThat(recommend(WorkoutLevel.EXPERT, null, at(7, "90", 10), at(7, "90", 10), at(7, "90", 10)).difficultyLevel()).isEqualTo(7);
    }

    @Test
    @DisplayName("28일 넘게 쉬면 두 단계 낮추고, 1 아래로는 안 내린다")
    void dropsAfterLongRest() {
        LocalDateTime edge = NOW.minusDays(28);
        assertThat(recommend(WorkoutLevel.EXPERT, null, at(7, "80", 22, edge)).difficultyLevel()).isEqualTo(7);
        var rested = recommend(WorkoutLevel.EXPERT, null, at(7, "90", 22, edge.minusSeconds(1)), at(7, "90", 22, edge.minusDays(2)), at(7, "90", 22, edge.minusDays(4)));
        assertThat(rested.difficultyLevel()).isEqualTo(5);
        assertThat(rested.reason()).contains("4주 넘게 쉬어 난이도 7에서 5로");
        var lowest = recommend(WorkoutLevel.EXPERT, null, at(1, "90", 10, edge.minusDays(1)));
        assertThat(lowest.difficultyLevel()).isEqualTo(1);
        assertThat(lowest.reason()).contains("가장 낮은 난이도에서 다시");
    }

    @Test
    @DisplayName("쉬고 돌아온 첫날의 기록에 쉬기 전 기록을 더해 올리지 않는다")
    void restBreaksTheStreak() {
        LocalDateTime before = NOW.minusDays(40);
        var result = recommend(WorkoutLevel.STARTER, null, at(1, "90", 10), at(1, "90", 10, before), at(1, "90", 10, before));
        assertThat(result.difficultyLevel()).isEqualTo(1);
        assertThat(result.reason()).contains("난이도 1로 1번");
    }

    @Test
    @DisplayName("올린 지 7일 안에는 또 올리지 않는다 — 내려온 뒤에는 상관없다")
    void waitsAWeekBetweenUpgrades() {
        LocalDateTime weekAgo = NOW.minusDays(7);
        var early = recommend(WorkoutLevel.STARTER, null, at(2, "90", 12), at(2, "90", 12), at(2, "90", 12, weekAgo.plusSeconds(1)), at(1, "90", 10, weekAgo));
        assertThat(early.difficultyLevel()).isEqualTo(2);
        assertThat(early.reason()).contains("7일이 지나면");
        assertThat(recommend(WorkoutLevel.STARTER, null, at(2, "90", 12), at(2, "90", 12), at(2, "90", 12, weekAgo), at(1, "90", 10, weekAgo)).difficultyLevel()).isEqualTo(3);
        assertThat(recommend(WorkoutLevel.STARTER, null, at(2, "90", 12), at(2, "90", 12), at(2, "90", 12), at(3, "50", 14)).difficultyLevel()).isEqualTo(3);
    }

    @Test
    @DisplayName("회원이 스스로 운동 수준을 높인 것은 «올린 지 7일» 로 세지 않는다")
    void ownLevelChangeDoesNotStartTheWait() {
        LocalDateTime changed = NOW.minusDays(1);
        assertThat(recommend(WorkoutLevel.INTERMEDIATE, changed, at(5, "90", 18), at(5, "90", 18), at(5, "90", 18), at(2, "90", 12, changed.minusSeconds(1))).difficultyLevel()).isEqualTo(6);
    }

    @Test
    @DisplayName("60% 이상 85% 미만이면 직전 난이도를 유지한다")
    void keepsLevel() {
        var result = recommend(WorkoutLevel.STARTER, null, at(6, "60", 20), at(6, "84", 20), at(6, "84", 20));
        assertThat(result.difficultyLevel()).isEqualTo(6);
        assertThat(result.reason()).contains("꾸준히 수행 중");
    }

    @Test
    @DisplayName("운동 수준을 바꾸면 그 전 세션은 보지 않고 새 수준에서 시작하고, 그 뒤 세션부터 다시 잇는다")
    void restartsWhenLevelChanges() {
        LocalDateTime changed = NOW.minusHours(1);
        assertThat(recommend(WorkoutLevel.ADVANCED, changed, at(2, "90", 12, changed.minusSeconds(1))).difficultyLevel()).isEqualTo(7);
        assertThat(recommend(WorkoutLevel.ADVANCED, changed, at(2, "90", 12, changed.minusSeconds(1))).reason()).contains("지금 고른 운동 수준");
        var after = recommend(WorkoutLevel.ADVANCED, changed, at(7, "90", 22, changed), at(7, "20", 22, changed.minusDays(1)));
        assertThat(after.difficultyLevel()).isEqualTo(7);
        assertThat(after.reason()).contains("1번").contains("90.0%");
    }

    @Test
    @DisplayName("세트 도입 전 세션(목표 횟수 없음)의 난이도 1 은 믿지 않는다")
    void ignoresSessionsWithoutTarget() {
        Session old = Session.builder().difficultyLevel(1).avgSyncRate(new BigDecimal("90")).totalReps(10).startTime(NOW).build();
        assertThat(recommend(WorkoutLevel.INTERMEDIATE, null, old).difficultyLevel()).isEqualTo(5);
    }

    @Test
    @DisplayName("REHAB 페르소나는 baseReps가 5, baseSyncRate가 50")
    void rehabPersona_usesLowerBaseline() {
        Member member = memberWith(WorkoutLevel.STARTER, SelectedPersona.REHAB); // 시작 level 1
        when(memberRepository.findById(MEMBER_ID)).thenReturn(Optional.of(member));
        when(sessionRepository.findByMemberIdAndExerciseIdAndStatusAndAvgSyncRateIsNotNullOrderByStartTimeDesc(
                eq(MEMBER_ID), anyLong(), eq(Status.COMPLETED), any())).thenReturn(List.of());

        NextSessionRecommendationResponseDto result = service.getNextSessionRecommendation(MEMBER_ID);

        assertThat(result.targetReps()).isEqualTo(5); // baseReps(5) + (1-1)*2
        assertThat(result.targetSyncRate()).isEqualByComparingTo("50.0");
    }

    private static Member memberWith(WorkoutLevel workoutLevel, SelectedPersona persona) {
        Member member = mock(Member.class);
        when(member.getWorkoutLevel()).thenReturn(workoutLevel);
        when(member.getSelectedPersona()).thenReturn(persona);
        return member;
    }

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 30, 9, 0);

    /** 최근 것부터 준다. */
    private NextSessionRecommendationResponseDto recommend(WorkoutLevel level, LocalDateTime changedAt, Session... newestFirst) {
        Member member = memberWith(level, SelectedPersona.BEGINNER);
        when(member.getWorkoutLevelChangedAt()).thenReturn(changedAt);
        when(memberRepository.findById(MEMBER_ID)).thenReturn(Optional.of(member));
        when(sessionRepository.findByMemberIdAndExerciseIdAndStatusAndAvgSyncRateIsNotNullOrderByStartTimeDesc(
                eq(MEMBER_ID), anyLong(), eq(Status.COMPLETED), any())).thenReturn(List.of(newestFirst));
        return service.getNextSessionRecommendation(MEMBER_ID);
    }

    /** 난이도 7(목표 22회)에서 점수는 좋은데 횟수가 이만큼인 세션. */
    private static Session short7(Integer totalReps) {
        return Session.builder().difficultyLevel(7).targetRepsPerSet(22).avgSyncRate(new BigDecimal("90")).totalReps(totalReps).startTime(NOW).build();
    }

    private static Session at(int level, String syncRate, int totalReps) {
        return at(level, syncRate, totalReps, NOW);
    }

    private static Session at(int level, String syncRate, int totalReps, LocalDateTime startTime) {
        return Session.builder().difficultyLevel(level).targetRepsPerSet(10).avgSyncRate(new BigDecimal(syncRate))
                .totalReps(totalReps).startTime(startTime).build();
    }
}
