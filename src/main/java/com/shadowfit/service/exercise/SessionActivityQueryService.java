package com.shadowfit.service.exercise;

import com.shadowfit.dto.report.detailreport.ExerciseSessionDto;
import com.shadowfit.dto.report.record.CalendarDayDto;
import com.shadowfit.dto.report.record.CalendarMainResponseDto;
import com.shadowfit.dto.report.record.DailyActivityResponseDto;
import com.shadowfit.dto.report.record.DailyLogSummaryDto;
import com.shadowfit.dto.report.record.WeeklyActivityResponseDto;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.global.util.SetSummaryFormatter;
import com.shadowfit.model.exercise.Session;
import com.shadowfit.model.exercise.Status;
import com.shadowfit.model.report.DailyLog;
import com.shadowfit.repository.exercise.SessionRepository;
import com.shadowfit.repository.exercise.SessionSetRepository;
import com.shadowfit.repository.report.DailyLogRepository;
import com.shadowfit.model.exercise.SessionSet;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.time.Clock;

/**
 * {@link SessionService} 에서 조회 전용 6개(주간/캘린더/일별 집계)를 뗀 클래스 (#176).
 *
 * <p>원래 있던 자리에서도 라이프사이클(쓰기) 로직과 공유하는 것이 {@code sessionRepository}
 * 하나뿐이었다 — 낙관적 락·아웃박스·타임아웃 판정 같은 {@link SessionService} 의 핵심 관심사와
 * 무관해서 뗐다. 같은 패키지에 이미 조회를 분리한 선례가 있다 — {@code SessionFeedbackQueryService}
 * (피드백 조회 전용) · {@code SessionQueryRepositoryImpl}(QueryDSL 동적 조회 전용).
 *
 * <p>순수 이동이라 로직은 바뀌지 않았다 — 원래 있던 주석도 그대로 옮겼다.
 */
@Service
@RequiredArgsConstructor
public class SessionActivityQueryService {
    private final SessionRepository sessionRepository;
    private final AttendanceService attendanceService;
    private final SessionSetRepository sessionSetRepository;
    private final DailyLogRepository dailyLogRepository;
    private final Clock clock; // «지금» 의 기준 — ClockConfig 빈(#640)

    @Transactional(readOnly = true)
    public WeeklyActivityResponseDto getWeeklyActivity(Long memberId) {

        // 1. 이번 주 시작일(월)과 종료일(일) 계산
        LocalDate today = LocalDate.now(clock);
        LocalDate startOfWeek = today.with(java.time.DayOfWeek.MONDAY);
        LocalDate endOfWeek = today.with(java.time.DayOfWeek.SUNDAY);

        // 2. 이번 주 모든 세션 조회 — exercise fetch join으로 N+1 방지
        List<Session> allWeekly = sessionRepository.findWeeklySessionsWithExercise(
                memberId, startOfWeek.atStartOfDay(), endOfWeek.atTime(23, 59, 59));

        // 이번 주 «완료 횟수·시간·칼로리» 합계와 요일 막대는 측정된 완료 세션만 센다 — 같은 응답의 summary(WeeklySummaryQueryRepository)·
        // 출석·일지와 같은 규칙이다. 시간 초과로 실패한 세션은 종료 시각이 «정리한 시각» 이라, 더하면 하지 않은 시간이 쌓인다.
        // 오늘 카드의 세션 목록은 아래에서 전부 보여 준다 — «측정 안 됨» 표시가 붙어 나가므로 사용자가 이유를 본다.
        List<Session> weeklySessions = allWeekly.stream()
                .filter(s -> s.getStatus() == Status.COMPLETED && s.isMeasured())
                .toList();

        // 3. 통계 계산 (Duration 계산 시 NPE 방어)
        int totalMinutes = weeklySessions.stream()
                .mapToInt(s -> {
                    if (s.getStartTime() == null || s.getEndTime() == null) return 0;
                    return (int) java.time.Duration.between(s.getStartTime(), s.getEndTime()).toMinutes();
                })
                .sum();

        // BigDecimal -> Double 변환 최적화
        double totalCalories = weeklySessions.stream()
                .map(s -> s.getCaloriesBurned() != null ? s.getCaloriesBurned() : java.math.BigDecimal.ZERO)
                .mapToDouble(java.math.BigDecimal::doubleValue)
                .sum();

        // 4. 요일별 그래프 데이터 가공
        List<DailyLogSummaryDto> dailyLogs = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            LocalDate date = startOfWeek.plusDays(i);
            int dailyMins = weeklySessions.stream()
                    .filter(s -> s.getStartTime() != null && s.getStartTime().toLocalDate().equals(date))
                    .mapToInt(this::calculateDuration)
                    .sum();

            dailyLogs.add(new DailyLogSummaryDto(
                    date.getDayOfWeek().getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.KOREAN),
                    dailyMins,
                    date.equals(today)
            ));
        }

        List<Session> todaySessions = allWeekly.stream()
                .filter(s -> s.getStartTime() != null && s.getStartTime().toLocalDate().equals(today))
                .toList();
        List<ExerciseSessionDto> todayDetails = toSessionDtos(todaySessions);

        return WeeklyActivityResponseDto.builder()
                .dateRange(String.format("%d월 %d일 - %s%d일", startOfWeek.getMonthValue(), startOfWeek.getDayOfMonth(),
                        startOfWeek.getMonth() == endOfWeek.getMonth() ? "" : endOfWeek.getMonthValue() + "월 ",
                        endOfWeek.getDayOfMonth()))
                .totalWorkouts(weeklySessions.size())
                .totalMinutes(totalMinutes)
                .totalCalories((int) totalCalories)
                .dailyLogs(dailyLogs)
                .todayDetails(todayDetails)
                .build();
    }

    @Transactional(readOnly = true)
    public CalendarMainResponseDto getCalendarMain(Long memberId, int year, int month) {
        // 연도는 DB DATETIME 이 담는 9999 까지(2026-12-24, 계약 시험이 찾음 — 더 크면 조회가 500 이었다).
        if (month < 1 || month > 12 || year < 1 || year > 9999) {
            // LocalDate.of 가 DateTimeException 으로 500 을 내기 전에 400 으로 막는다 (#733).
            // 모임 캘린더(GroupAttendanceCalendarService.monthlyCalendar)와 같은 모양.
            throw new BusinessException(ErrorCode.INVALID_INPUT_VALUE);
        }
        // 1. 해당 월의 모든 세션 조회
        LocalDate startOfMonth = LocalDate.of(year, month, 1);
        LocalDate endOfMonth = startOfMonth.with(java.time.temporal.TemporalAdjusters.lastDayOfMonth());

        List<Session> monthlySessions = sessionRepository.findByMemberIdAndStartTimeBetween(
                memberId, startOfMonth.atStartOfDay(), endOfMonth.atTime(23, 59, 59));

        // 2. 상단 카드 데이터 계산 (평균 싱크로율)
        // avg_sync_rate 는 nullable — 분석 전/실패 세션은 값이 없다. 예전엔 null 을 0.0 으로
        // 치환해 평균에 넣었는데, 그러면 "측정 안 됨"이 "싱크로율 0%"로 집계돼 사용자에게
        // 보이는 평균이 실제보다 낮아진다. 값이 있는 세션만으로 평균을 낸다.
        double avgSyncRate = monthlySessions.stream()
                .map(Session::getAvgSyncRate)
                .filter(java.util.Objects::nonNull)
                .mapToDouble(java.math.BigDecimal::doubleValue)
                .average()
                .orElse(0.0);

        // 3. 달력 날짜별 기록 여부 표시
        List<CalendarDayDto> dayDtos = monthlySessions.stream()
                .map(s -> s.getStartTime().toLocalDate())
                .distinct()
                .map(date -> {
                    CalendarDayDto dto = new CalendarDayDto();
                    dto.setDate(date.toString());
                    dto.setHasRecord(true);

                    // 월 평균과 같은 이유로 값 없는 세션은 평균에서 제외한다(0점으로 치지 않음)
                    // 하나도 없으면 null — 0.0 으로 주면 앱이 «위험» 빨간 점을 찍는다.
                    java.util.OptionalDouble dailyAvg = monthlySessions.stream()
                            .filter(s -> s.getStartTime().toLocalDate().equals(date))
                            .map(Session::getAvgSyncRate)
                            .filter(java.util.Objects::nonNull)
                            .mapToDouble(java.math.BigDecimal::doubleValue)
                            .average();

                    dto.setDailyAvgSyncRate(dailyAvg.isPresent() ? dailyAvg.getAsDouble() : null);

                    return dto;
                })
                .collect(Collectors.toList());

        CalendarMainResponseDto response = new CalendarMainResponseDto();
        // 운동일수는 출석과 같은 뜻이라 측정된 것이 없는 세션만 있던 날은 세지 않는다(사용자 결정 2026-11-22). 달력의 «기록 있음» 점(records)은
        // 그대로 둔다 — 눌러서 «측정 안 됨» 세션을 볼 수 있어야 하므로 «볼 기록이 있다» 와 «운동했다» 를 구분한다.
        response.setMonthlyExerciseDays((int) monthlySessions.stream().filter(Session::isMeasured)
                .map(s -> s.getStartTime().toLocalDate()).distinct().count());
        response.setTotalAvgSyncRate((int) avgSyncRate);
        // 연속일수는 출석 정의(COMPLETED 만, 창 없이 커서)를 한곳에 둔 AttendanceService 가 센다 —
        // 예전엔 여기서 status 전부·100일 창으로 따로 셌다(social-cheer-and-group-feed.md §3-B).
        response.setConsecutiveDays(attendanceService.currentStreak(memberId, LocalDate.now(clock)));

        response.setYear(year);   // 파라미터로 받은 year 세팅
        response.setMonth(month); // 파라미터로 받은 month 세팅

        response.setRecords(dayDtos);

        return response;
    }

    // 달력에서 특정 날짜 클릭 시 그 날의 운동 목록 조회.
    // 주간 요약의 todayDetails 와 동일한 매핑(toSessionDto)을 재사용 — 오늘/과거 날짜 구분 없이 일관.
    @Transactional(readOnly = true)
    public DailyActivityResponseDto getDailyActivity(Long memberId, LocalDate date) {
        List<Session> sessions = sessionRepository.findByMemberIdAndStartTimeBetween(
                memberId, date.atStartOfDay(), date.atTime(23, 59, 59));

        List<ExerciseSessionDto> details = toSessionDtos(sessions.stream()
                .filter(s -> s.getStartTime() != null)
                .toList());

        // 그 날의 일지(메모·기분). 행이 없거나 운동 집계만 있는 행이면 둘 다 null.
        Optional<DailyLog> log = dailyLogRepository.findByMemberIdAndLogDate(memberId, date);

        return DailyActivityResponseDto.builder()
                .date(date.toString())
                .totalWorkouts(details.size())
                .sessions(details)
                .memo(log.map(DailyLog::getMemo).orElse(null))
                .mood(log.map(DailyLog::getMood).orElse(null))
                .build();
    }

    // Session → ExerciseSessionDto 공용 매핑 (주간 todayDetails / 일별 조회 공유).
    // 세트 행(V26)은 세션 수만큼 쿼리가 나가지 않게 IN 한 방으로 읽어 세션별로 나눈다.
    private List<ExerciseSessionDto> toSessionDtos(List<Session> sessions) {
        if (sessions.isEmpty()) return List.of();
        Map<Long, List<SessionSet>> setsBySession = sessionSetRepository
                .findBySessionIdInOrderBySessionIdAscSetNoAsc(sessions.stream().map(Session::getId).toList())
                .stream()
                .collect(Collectors.groupingBy(set -> set.getSession().getId()));
        return sessions.stream()
                .map(s -> toSessionDto(s, setsBySession.getOrDefault(s.getId(), List.of())))
                .collect(Collectors.toList());
    }

    private ExerciseSessionDto toSessionDto(Session s, List<SessionSet> sets) {
        ExerciseSessionDto detail = new ExerciseSessionDto();
        detail.setSessionId(s.getId());
        detail.setExerciseName(s.getExercise().getName());
        // 세트 표기는 SetSummaryFormatter 한 곳에서만 만든다 — 과거 여기만 "0세트"로 어긋나
        // 같은 세션이 화면마다 0/1세트로 다르게 보였음(#69).
        detail.setSetSummary(SetSummaryFormatter.format(sets, s.getTotalReps()));
        detail.setSyncRate(s.getAvgSyncRate() != null ? s.getAvgSyncRate().doubleValue() : 0.0);
        detail.setScoreAvailable(s.getAvgSyncRate() != null);
        detail.setSyncGoodThreshold(s.getExercise().getSyncGoodThreshold().doubleValue());
        detail.setSyncWarnThreshold(s.getExercise().getSyncWarnThreshold().doubleValue());
        // 측정된 것이 없는 세션(0회 + 점수 없음) — AI 가 사람을 못 찾았거나 rep 이 하나도 안 나온 경우. 점수가 null 인 것은
        // «횟수만 재는 종목» 도 마찬가지라 총 횟수를 함께 본다. 평균 싱크로율은 미인정 시도를 포함하므로(2026-10-21) 시도만 있어도 측정된 것이다.
        detail.setMeasured(s.isMeasured());
        detail.setMeasurementStatus(s.getMeasurementStatus() == null ? null : s.getMeasurementStatus().name());
        return detail;
    }

    private int calculateDuration(Session session) {
        if (session.getStartTime() == null || session.getEndTime() == null) {
            return 0;
        }
        return (int) java.time.Duration.between(session.getStartTime(), session.getEndTime()).toMinutes();
    }

}
