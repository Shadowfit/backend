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
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 다음 세션 강도·볼륨 추천 (BE-08, recommendation-algorithm.md §6-1).
 *
 * <p>온보딩에서 고른 운동 수준은 <b>시작점</b>일 뿐이다. 그 종목을 한 번이라도 끝냈으면 직전 세션의
 * {@code difficultyLevel}(세션 시작 때 {@code SessionService.createSession} 이 이 추천으로 채운다)에서 한 단계씩
 * 오르내린다. 회원이 운동 수준을 바꾸면 그 전 세션은 보지 않고 새 수준에서 다시 시작한다.
 *
 * <p>같은 난이도로 {@value #RECENT_SESSION_WINDOW}번, 매번 세트당 목표 횟수를 채우고 평균이 기준 이상이어야 올린다.
 * 올린 지 {@value #MIN_DAYS_BETWEEN_UPGRADES}일 안에는 또 올리지 않는다. 평균은 지금 난이도로 한 것만 낸다 — 섞으면 한 번
 * 올라간 뒤 옛 점수로 매번 또 오른다. 내리는 것은 {@value #LOW_SCORE_STREAK}번 이어서 점수가 낮거나
 * {@value #RECENT_SESSION_WINDOW}번 모두 목표 횟수에 많이 모자랄 때다. {@value #LONG_REST_DAYS}일 넘게 쉬면
 * {@value #LONG_REST_LEVEL_DROP}단계 낮춰 다시 시작한다(§12). 저장은 하지 않으므로 GET 은 여전히 멱등하다.
 *
 * <p>원 규칙(§6)의 «하락 추세» 는 구현하지 않는다 — 3개로는 추세를 판정하기에 얇다.
 */
@Service
@RequiredArgsConstructor
public class RecommendationService {

    // GET /recommendations/next-session 의 기본 종목. 2026-09-22 세트 도입 때 종목을 파라미터로 뺐다
    // (getNextSessionRecommendation(memberId, exerciseId)) — 세션 시작이 «그 종목의» 최근 세션으로
    // 세트당 목표를 채우기 위해서다. 화면 API 는 아직 스쿼트만 부르므로 기본값을 남긴다.
    private static final Long SQUAT_EXERCISE_ID = 1L;

    // 규칙 임계값 — 🔴 미검증 잠정치(recommendation-algorithm.md §6·§9, 2026-08-30 사용자
    // confirm: 실사용자 데이터가 없어 다른 값으로 바꿀 근거도 없다는 점을 인정하고 그대로 채택).
    // 실사용자 데이터 확보 후 재조정 대상.
    private static final int RECENT_SESSION_WINDOW = 3;
    private static final double UPGRADE_AVG_SYNC_RATE_THRESHOLD = 85.0;
    private static final double DOWNGRADE_SYNC_RATE_THRESHOLD = 60.0;

    // 가상 회원 실험(§12)에서 찾은 네 경우를 막는 값 — 🔴 미검증. 규칙 넷은 2026-12-31 사용자 confirm.
    private static final int LOW_SCORE_STREAK = 2;
    private static final double SHORTFALL_RATIO = 0.8;
    private static final int LONG_REST_DAYS = 28;
    private static final int LONG_REST_LEVEL_DROP = 2;
    private static final int MIN_DAYS_BETWEEN_UPGRADES = 7;
    // «올린 지 7일» 을 알려면 지금 난이도의 첫 세션까지 봐야 한다. 하루 네 번씩 해도 닿는 수.
    private static final int FETCH_LIMIT = 30;

    private static final int MIN_LEVEL = 1;
    private static final int MAX_LEVEL = 10;

    private final SessionRepository sessionRepository;
    private final MemberRepository memberRepository;
    private final Clock clock; // «지금» 의 기준 — ClockConfig 빈(#640)

    @Transactional(readOnly = true)
    public NextSessionRecommendationResponseDto getNextSessionRecommendation(Long memberId) {
        return getNextSessionRecommendation(memberId, SQUAT_EXERCISE_ID);
    }

    /**
     * 종목별 추천 — 세션 시작({@code SessionService.createSession})이 body 에 세트당 목표가 없을 때 이 값으로
     * 채운다. 최근 세션은 <b>같은 종목</b>만 본다: 런지 세션의 목표를 스쿼트 이력으로 정하면 «안정적이라
     * 상향» 의 근거가 다른 운동이 된다.
     */
    @Transactional(readOnly = true)
    public NextSessionRecommendationResponseDto getNextSessionRecommendation(Long memberId, Long exerciseId) {
        Member member = memberRepository.findById(memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));

        List<Session> recentCompleted = sessionRepository.findByMemberIdAndExerciseIdAndStatusAndAvgSyncRateIsNotNullOrderByStartTimeDesc(
                memberId, exerciseId, Status.COMPLETED, Limit.of(FETCH_LIMIT));

        SelectedPersona persona = member.getSelectedPersona();
        List<Session> usable = usable(recentCompleted, member.getWorkoutLevelChangedAt());
        List<Session> current = atCurrentLevel(usable);
        if (current.isEmpty()) {
            return buildRecommendation(coldStartLevel(member.getWorkoutLevel()), persona,
                    recentCompleted.isEmpty()
                            ? "아직 측정된 운동 기록이 없어 프로필 기준 시작 난이도로 추천합니다."
                            : "지금 고른 운동 수준에 맞춘 시작 난이도로 추천합니다.");
        }

        LocalDateTime now = LocalDateTime.now(clock);
        int level = clamp(current.getFirst().getDifficultyLevel());
        if (current.getFirst().getStartTime().isBefore(now.minusDays(LONG_REST_DAYS))) {
            int lowered = clamp(level - LONG_REST_LEVEL_DROP);
            return buildRecommendation(lowered, persona, lowered == level
                    ? "%d주 넘게 쉬어 가장 낮은 난이도에서 다시 시작합니다.".formatted(LONG_REST_DAYS / 7)
                    : "%d주 넘게 쉬어 난이도 %d에서 %d로 낮춰 다시 시작합니다.".formatted(LONG_REST_DAYS / 7, level, lowered));
        }

        List<Session> recent = current.subList(0, Math.min(RECENT_SESSION_WINDOW, current.size()));
        int count = recent.size();
        double avg = averageSyncRate(recent).doubleValue();
        int goalReps = targetReps(level, persona);
        String head = "난이도 %d로 %d번, 운동별 평균 싱크로율 %.1f%%".formatted(level, count, avg);
        String reason;

        boolean lowTwice = count >= LOW_SCORE_STREAK
                && recent.stream().limit(LOW_SCORE_STREAK).allMatch(RecommendationService::isLowScore);
        boolean fellShort = count == RECENT_SESSION_WINDOW && recent.stream().allMatch(s -> fellShort(s, goalReps));

        if (lowTwice || fellShort) {
            String why = lowTwice ? "로 폼 안정이 우선" : "이지만 매번 목표 횟수에 많이 모자람";
            reason = head + why + (level == MIN_LEVEL
                    ? " → 가장 낮은 난이도를 유지합니다."
                    : " → 난이도를 한 단계 내립니다.");
            level = clamp(level - 1);
        } else if (isLowScore(recent.getFirst())) {
            reason = head + " → 직전 점수가 낮아 난이도를 유지하고 한 번 더 지켜봅니다.";
        } else if (avg < UPGRADE_AVG_SYNC_RATE_THRESHOLD) {
            reason = head + "로 꾸준히 수행 중 → 현재 난이도를 유지합니다.";
        } else if (level == MAX_LEVEL) {
            reason = head + "로 안정적 → 가장 높은 난이도를 유지합니다.";
        } else if (count < RECENT_SESSION_WINDOW) {
            reason = head + "로 안정적 → %d번 채우면 난이도를 올립니다.".formatted(RECENT_SESSION_WINDOW);
        } else if (recent.stream().anyMatch(s -> s.getTotalReps() == null || s.getTotalReps() < goalReps)) {
            reason = head + "로 안정적 → 매번 %d회를 채우면 난이도를 올립니다.".formatted(goalReps);
        } else if (raisedRecently(usable, current, now)) {
            reason = head + "로 안정적 → 올린 지 %d일이 지나면 난이도를 또 올립니다.".formatted(MIN_DAYS_BETWEEN_UPGRADES);
        } else {
            reason = head + "로 안정적 → 난이도를 한 단계 올립니다.";
            level = clamp(level + 1);
        }
        return buildRecommendation(level, persona, reason);
    }

    /**
     * 회원이 운동 수준을 바꾼 뒤의 세션들. 세트 도입(V26) 전 세션은 난이도가 늘 1 로 저장돼 있어 믿지 않는다 —
     * 세트당 목표가 비어 있는 것으로 가린다.
     */
    private static List<Session> usable(List<Session> newestFirst, LocalDateTime levelChangedAt) {
        return newestFirst.stream()
                .takeWhile(s -> s.getTargetRepsPerSet() != null && s.getDifficultyLevel() != null)
                .takeWhile(s -> levelChangedAt == null || !s.getStartTime().isBefore(levelChangedAt))
                .toList();
    }

    /** 가장 최근 세션과 같은 난이도로, 오래 쉬지 않고 이어서 한 세션들. 비면 시작 난이도를 쓴다. */
    private static List<Session> atCurrentLevel(List<Session> usable) {
        int end = 0;
        while (end < usable.size()
                && usable.get(end).getDifficultyLevel().equals(usable.getFirst().getDifficultyLevel())
                // 쉬기 전 점수로 돌아온 첫날에 바로 올리지 않게 끊는다 (난이도 1·2 는 내려도 같은 난이도일 수 있다)
                && (end == 0 || !usable.get(end).getStartTime().isBefore(usable.get(end - 1).getStartTime().minusDays(LONG_REST_DAYS)))) {
            end++;
        }
        return usable.subList(0, end);
    }

    /** 지금 난이도가 «올라서» 시작됐고 그 첫 세션이 아직 {@value #MIN_DAYS_BETWEEN_UPGRADES}일이 안 됐나. */
    private static boolean raisedRecently(List<Session> usable, List<Session> current, LocalDateTime now) {
        return current.size() < usable.size()
                && usable.get(current.size()).getDifficultyLevel() < current.getLast().getDifficultyLevel()
                && current.getLast().getStartTime().isAfter(now.minusDays(MIN_DAYS_BETWEEN_UPGRADES));
    }

    private static boolean isLowScore(Session s) {
        return s.getAvgSyncRate().doubleValue() < DOWNGRADE_SYNC_RATE_THRESHOLD;
    }

    /** 목표에 많이 모자랐나. 회원이 스스로 낮춰 잡은 목표를 채운 것은 모자란 것이 아니고, 횟수를 모르면 모자라다고 보지 않는다. */
    private static boolean fellShort(Session s, int goalReps) {
        return s.getTotalReps() != null
                && s.getTotalReps() < Math.min(goalReps, s.getTargetRepsPerSet()) * SHORTFALL_RATIO;
    }

    // workoutLevel(자기신고 숙련도 5단계) → 시작 level(1~10) 매핑. 🔴 근거 없는 잠정치 —
    // 5단계를 1~10 범위에 고르게 편 것뿐(recommendation-algorithm.md §4·§9, 2026-08-30 사용자
    // confirm). 온보딩 전이라 workoutLevel이 null이면 가장 낮은 단계로(안전 우선).
    private static int coldStartLevel(WorkoutLevel workoutLevel) {
        if (workoutLevel == null) {
            return MIN_LEVEL;
        }
        return switch (workoutLevel) {
            case STARTER -> 1;
            case BEGINNER -> 3;
            case INTERMEDIATE -> 5;
            case ADVANCED -> 7;
            case EXPERT -> 9;
        };
    }

    /** «운동별 평균» — 다른 화면의 «평균 싱크로율»(동작마다 한 표)과 일부러 다르다. 최근 몇 번의 흐름을 보므로 운동 하나가 한 표다. */
    private static BigDecimal averageSyncRate(List<Session> sessions) {
        BigDecimal sum = sessions.stream()
                .map(Session::getAvgSyncRate)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return sum.divide(BigDecimal.valueOf(sessions.size()), 2, RoundingMode.HALF_UP);
    }

    private static int clamp(int level) {
        return Math.max(MIN_LEVEL, Math.min(MAX_LEVEL, level));
    }

    private static int targetReps(int level, SelectedPersona persona) {
        return (persona == SelectedPersona.REHAB ? 5 : 10) + (level - 1) * 2;
    }

    // docs/12-persona-difficulty.md의 getDifficultyConfig를 그대로 Java로 옮긴 것 — 이 공식이
    // 백엔드에 실제로 들어가는 건 이번이 처음이다(그전엔 TS 설계 문서로만 존재).
    private static NextSessionRecommendationResponseDto buildRecommendation(
            int level, SelectedPersona persona, String reason) {
        double baseSyncRate = switch (persona) {
            case BEGINNER -> 60.0;
            case ADVANCED -> 85.0;
            case DIET -> 70.0;
            case REHAB -> 50.0;
        };

        BigDecimal targetSyncRate = BigDecimal.valueOf(Math.min(baseSyncRate + (level - 1) * 2, 95.0))
                .setScale(1, RoundingMode.HALF_UP);
        int restTimeSec = Math.max(90 - (level - 1) * 5, 30);

        return new NextSessionRecommendationResponseDto(level, targetReps(level, persona), targetSyncRate, restTimeSec, reason);
    }
}
