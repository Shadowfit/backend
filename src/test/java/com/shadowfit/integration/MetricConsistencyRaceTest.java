package com.shadowfit.integration;

import com.shadowfit.dto.admin.AdminDailyStatDto;
import com.shadowfit.dto.report.record.CalendarDayDto;
import com.shadowfit.dto.report.record.CalendarMainResponseDto;
import com.shadowfit.dto.report.record.WeeklyActivityResponseDto;
import com.shadowfit.dto.report.weekly.WeeklyTotalsDto;
import com.shadowfit.dto.pattern.IntensityTrendResponseDto.WeeklyIntensity;
import com.shadowfit.repository.exercise.SessionRepository;
import com.shadowfit.repository.exercise.SyncRateAverage;
import com.shadowfit.repository.report.DailyLogRepository;
import com.shadowfit.service.Analysis.PatternAnalysisService;
import com.shadowfit.service.admin.AdminInsightService;
import com.shadowfit.service.admin.AdminStatsService;
import com.shadowfit.service.exercise.AttendanceService;
import com.shadowfit.service.exercise.SessionActivityQueryService;
import com.shadowfit.service.report.WeeklySummaryService;
import com.shadowfit.support.MySqlContainerSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 같은 이름의 숫자가 화면마다 같은가 (#1443, docs/53-metric-definitions.md).
 *
 * <p>한 주에 운동을 심고 그 주의 일요일 밤에 본다. 그 주가 «이번 주» 이자 «이번 달» 이자 «가입 뒤 전부» 라서 화면마다 기간이 달라도 답은 하나여야 한다.
 * 점수와 횟수를 일부러 다 다르게 잡았다 — 운동마다 같은 무게로 평균 내면 {@value #SESSION_MEAN} 이 나와 걸린다.
 */
@SpringBootTest(properties = "scheduling.enabled=false")
@ActiveProfiles("race")
@Transactional
@DisplayName("지표 — 같은 이름의 숫자는 화면마다 같다 (실 MySQL)")
class MetricConsistencyRaceTest extends MySqlContainerSupport {

    /** 다른 시험과 겹치지 않는 먼 주. 2036-09-01 은 월요일이다. */
    private static final LocalDate MONDAY = LocalDate.of(2036, 9, 1);
    private static final LocalDate SUNDAY = MONDAY.plusDays(6);

    /** (60×2 + 90×50 + 79.6×(10+5) + 40×3) / 70 = 5934 / 70 */
    private static final String AVERAGE = "84.77";
    private static final double SESSION_MEAN = 67.4;
    private static final int MINUTES = 5 + 30 + 9 + 8 + 4;

    @TestConfiguration
    static class Config {
        @Bean
        @Primary
        Clock sundayNight() {
            ZoneId seoul = ZoneId.of("Asia/Seoul");
            return Clock.fixed(SUNDAY.atTime(21, 0).atZone(seoul).toInstant(), seoul);
        }
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private SessionActivityQueryService activity;
    @Autowired private PatternAnalysisService patterns;
    @Autowired private WeeklySummaryService weekly;
    @Autowired private AdminInsightService insight;
    @Autowired private AdminStatsService stats;
    @Autowired private AttendanceService attendance;
    @Autowired private SessionRepository sessions;
    @Autowired private DailyLogRepository dailyLogs;

    private long memberId;
    private long exerciseId;

    @BeforeEach
    void seed() {
        jdbc.update("INSERT INTO users (email, username, password, role, created_at) VALUES ('metric@test.com', '지표', 'x', 'USER', ?)",
                MONDAY.minusDays(60).atStartOfDay());
        memberId = jdbc.queryForObject("SELECT id FROM users WHERE email = 'metric@test.com'", Long.class);
        exerciseId = jdbc.queryForObject("SELECT MIN(id) FROM exercises", Long.class);

        session(0, "COMPLETED", 2, 60.0, 5 * 60 + 50, 10.4, 0);
        session(1, "COMPLETED", 50, 90.0, 30 * 60, 100.4, 0);
        session(1, "COMPLETED", 10, 79.6, 9 * 60 + 59, 20.4, 5);      // 같은 날 두 번째
        session(2, "COMPLETED", 12, null, 8 * 60, 15.4, 0);           // 횟수만 세는 종목 — 평균에는 없고 시간에는 있다
        session(3, "FAILED", 30, 10.0, 120 * 60, 500.0, 0);           // 아래 셋은 어디에도 안 들어간다
        session(4, "COMPLETED", 0, null, 60 * 60, 300.0, 0);
        session(4, "CANCELLED", 0, null, 60 * 60, null, 0);
        session(5, "COMPLETED", 0, 40.0, 4 * 60, 5.0, 3);             // 시도만 세 번
    }

    private void session(int day, String status, int reps, Double score, int seconds, Double calories, int rejected) {
        int hour = 9 + jdbc.queryForObject("SELECT COUNT(*) FROM exercise_sessions WHERE member_id = ?", Integer.class, memberId);
        LocalDateTime start = MONDAY.plusDays(day).atTime(hour, 0);
        jdbc.update("INSERT INTO exercise_sessions (member_id, exercise_id, status, start_time, end_time, total_reps, avg_sync_rate, calories_burned) "
                + "VALUES (?,?,?,?,?,?,?,?)", memberId, exerciseId, status, start, start.plusSeconds(seconds), reps, score, calories);
        long id = jdbc.queryForObject("SELECT MAX(id) FROM exercise_sessions WHERE member_id = ?", Long.class, memberId);
        for (int i = 1; i <= rejected; i++) {
            jdbc.update("INSERT INTO exercise_rejected_attempts (session_id, attempt_no, reason, sync_rate, timestamp_sec) "
                    + "VALUES (?,?,'DEPTH_NOT_CONFIRMED',?,?)", id, i, 50, i);
        }
    }

    @Test
    @DisplayName("평균 싱크로율 — 홈, 추이 카드, 주간 리포트, 관리자 회원 상세가 같다")
    void averageSyncRate() {
        assertThat(thisWeek().avgSyncRate()).as("활동 탭 추이 카드").isEqualByComparingTo(AVERAGE);
        assertThat(totals().repWeightedSyncRate()).as("주간 리포트·AI 총평·기록 질문").isEqualByComparingTo(AVERAGE);
        assertThat(calendar().getTotalAvgSyncRate()).as("홈의 이번 달 — 정수로 반올림").isEqualTo(85);
        assertThat(insight.memberDetail(memberId).averageSyncRate()).as("관리자 회원 상세 — 소수 첫째 자리").isEqualTo(84.8);
        assertThat(SyncRateAverage.of(sessions.findScoreSamples(memberId, MONDAY.atStartOfDay(), SUNDAY.plusDays(1).atStartOfDay())))
                .as("자바 식과 SQL 식").isEqualByComparingTo(AVERAGE);
    }

    @Test
    @DisplayName("하루 평균 — 달력의 점과 관리자 일별 추이가 날마다 같고, 점수가 없는 날은 둘 다 비어 있다")
    void dailyAverage() {
        Map<String, Double> dots = calendar().getRecords().stream()
                .filter(d -> d.getDailyAvgSyncRate() != null)
                .collect(Collectors.toMap(CalendarDayDto::getDate, d -> Math.round(d.getDailyAvgSyncRate() * 10) / 10.0));
        Map<String, Double> admin = insight.daily(7, SUNDAY).stream()
                .filter(d -> d.averageSyncRate() != null)
                .collect(Collectors.toMap(d -> d.date().toString(), AdminDailyStatDto::averageSyncRate));

        assertThat(dots).isEqualTo(admin).containsExactlyInAnyOrderEntriesOf(Map.of(
                "2036-09-01", 60.0,
                "2036-09-02", 87.6,      // (90×50 + 79.6×15) / 65
                "2036-09-06", 40.0));
    }

    @Test
    @DisplayName("관리자 «오늘» 평균과 일별 추이의 오늘이 같다")
    void adminToday() {
        assertThat(stats.getOverview().todayAverageSyncRate()).as("운동이 없는 날").isNull();
        session(6, "COMPLETED", 2, 60.0, 300, null, 0);
        session(6, "COMPLETED", 6, 80.0, 300, null, 0);

        assertThat(stats.getOverview().todayAverageSyncRate()).isEqualTo(75.0);
        assertThat(insight.daily(1, SUNDAY)).singleElement().extracting(AdminDailyStatDto::averageSyncRate).isEqualTo(75.0);
    }

    @Test
    @DisplayName("운동 횟수·시간·칼로리 — 활동 탭, 추이 카드, 주간 리포트, 일지가 같다")
    void workoutTotals() {
        WeeklyActivityResponseDto week = activity.getWeeklyActivity(memberId);

        assertThat(week.getTotalWorkouts()).as("완료 횟수").isEqualTo(5).isEqualTo((int) totals().sessions());
        assertThat(totals().totalReps()).isEqualTo(74);
        assertThat(week.getTotalMinutes()).as("운동 시간").isEqualTo(MINUTES);
        assertThat(thisWeek().totalMinutes()).as("추이 카드의 운동 시간").isEqualTo(MINUTES);
        assertThat(week.getTotalCalories()).as("칼로리 151.6 — 버리지 않고 반올림").isEqualTo(152);

        for (int i = 0; i < 7; i++) {
            LocalDate day = MONDAY.plusDays(i);
            jdbc.update("INSERT INTO daily_logs (member_id, log_date) VALUES (?, ?)", memberId, day);
            dailyLogs.recomputeStats(memberId, day, day.atStartOfDay(), day.plusDays(1).atStartOfDay());
        }
        assertThat(jdbc.queryForObject("SELECT SUM(total_exercise_time) FROM daily_logs WHERE member_id = ?", Integer.class, memberId))
                .as("일지의 운동 시간").isEqualTo(MINUTES);
        assertThat(jdbc.queryForObject("SELECT SUM(total_calories) FROM daily_logs WHERE member_id = ?", Double.class, memberId))
                .as("일지의 칼로리").isEqualTo(151.6);
    }

    @Test
    @DisplayName("운동한 날 — 홈, 주간 리포트, 출석이 같다")
    void activeDays() {
        assertThat(calendar().getMonthlyExerciseDays()).isEqualTo(4)
                .isEqualTo((int) totals().activeDays())
                .isEqualTo(attendance.attendedDays(memberId, MONDAY, SUNDAY).size());
    }

    @Test
    @DisplayName("달력 — 그 달 마지막 1초의 운동도 평균에 들어가고, 받을 수 있는 마지막 달(9999-12)도 조회된다")
    void calendarEdges() {
        jdbc.update("INSERT INTO exercise_sessions (member_id, exercise_id, status, start_time, end_time, total_reps, avg_sync_rate) "
                + "VALUES (?,?,'COMPLETED','2036-08-31 23:59:59','2036-09-01 00:05:00',5,71)", memberId, exerciseId);

        assertThat(activity.getCalendarMain(memberId, 2036, 8).getTotalAvgSyncRate()).isEqualTo(71);
        assertThat(activity.getCalendarMain(memberId, 9999, 12).getRecords()).isEmpty();
    }

    private CalendarMainResponseDto calendar() {
        return activity.getCalendarMain(memberId, 2036, 9);
    }

    private WeeklyTotalsDto totals() {
        return weekly.getWeeklySummary(memberId, SUNDAY).thisWeek();
    }

    private WeeklyIntensity thisWeek() {
        List<WeeklyIntensity> weeks = patterns.getIntensityTrend(memberId, MONDAY.minusDays(60).atStartOfDay()).weeklyTrend();
        return weeks.stream().collect(Collectors.toMap(WeeklyIntensity::weekStart, Function.identity())).get(MONDAY);
    }
}
