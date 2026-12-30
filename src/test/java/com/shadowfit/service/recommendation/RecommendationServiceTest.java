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
import java.time.LocalDateTime;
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
        service = new RecommendationService(sessionRepository, memberRepository);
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
    @DisplayName("60% 미만이면 한 번만 해도 직전 난이도에서 내리고, 1 아래로는 안 내린다")
    void stepsDown() {
        assertThat(recommend(WorkoutLevel.EXPERT, null, at(4, "59.99", 16), at(5, "90", 18), at(5, "90", 18)).difficultyLevel()).isEqualTo(3);
        var lowest = recommend(WorkoutLevel.STARTER, null, at(1, "40", 10));
        assertThat(lowest.difficultyLevel()).isEqualTo(1);
        assertThat(lowest.reason()).contains("폼 안정이 우선").contains("유지");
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

    private static Session at(int level, String syncRate, int totalReps) {
        return at(level, syncRate, totalReps, NOW);
    }

    private static Session at(int level, String syncRate, int totalReps, LocalDateTime startTime) {
        return Session.builder().difficultyLevel(level).targetRepsPerSet(10).avgSyncRate(new BigDecimal(syncRate))
                .totalReps(totalReps).startTime(startTime).build();
    }
}
