package com.shadowfit.service.audit;

import com.shadowfit.dto.admin.DerivedValueDiffDto;
import com.shadowfit.dto.admin.DerivedValueDiffDto.DerivedValueField;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 일지의 운동 시간·칼로리를 완료된 세션의 합과 비교한다 (#1410). 읽기만 한다.
 *
 * <p>합계 식은 {@code DailyLogRepository.recomputeStats} 와 같아야 한다 — 다르면 고친 뒤에도 «다르다» 로 남는다
 * ({@code DerivedValueAuditRaceTest} 가 고친 뒤 0건인지 본다). 일지 행이 아예 없는 날도 찾는다.
 * {@code TIMESTAMPDIFF} 가 H2 에서는 절삭이 아니라서 시험은 실 MySQL 에서만 한다.
 */
@Component
@RequiredArgsConstructor
class DailyLogCheck {

    private static final String SQL = """
            SELECT k.member_id, k.log_date, MAX(k.row_exists) AS row_exists,
                   SUM(k.stored_minutes) AS stored_minutes, SUM(k.minutes) AS minutes,
                   SUM(k.stored_calories) AS stored_calories, SUM(k.calories) AS calories
            FROM (
                SELECT member_id, log_date, 1 AS row_exists, COALESCE(total_exercise_time, 0) AS stored_minutes, 0 AS minutes,
                       COALESCE(total_calories, 0) AS stored_calories, 0 AS calories
                FROM daily_logs WHERE log_date >= ? AND log_date < ?%1$s
                UNION ALL
                SELECT member_id, DATE(start_time), 0, 0, TIMESTAMPDIFF(MINUTE, start_time, end_time), 0, COALESCE(calories_burned, 0)
                FROM exercise_sessions
                WHERE status = 'COMPLETED' AND (total_reps > 0 OR avg_sync_rate IS NOT NULL)
                  AND start_time >= ? AND start_time < ?%1$s
            ) k
            GROUP BY k.member_id, k.log_date
            HAVING row_exists = 0 OR stored_minutes <> minutes OR stored_calories <> calories
            """;

    private final JdbcTemplate jdbc;

    /** {@code from} 부터 {@code to} 전날까지. 날짜·회원 순으로 최대 {@code limit} 건. */
    List<DerivedValueDiffDto> find(LocalDate from, LocalDate to, int limit) {
        return jdbc.query(SQL.formatted("") + "ORDER BY k.log_date, k.member_id LIMIT ?",
                (rs, n) -> diff(rs.getLong("member_id"), rs.getObject("log_date", LocalDate.class), rs.getInt("row_exists") == 1,
                        rs.getLong("stored_minutes"), rs.getLong("minutes"),
                        rs.getBigDecimal("stored_calories"), rs.getBigDecimal("calories")),
                from, to, from.atStartOfDay(), to.atStartOfDay(), limit);
    }

    List<DerivedValueDiffDto> findOne(long memberId, LocalDate day) {
        LocalDate next = day.plusDays(1);
        return jdbc.query(SQL.formatted(" AND member_id = ?"),
                (rs, n) -> diff(memberId, day, rs.getInt("row_exists") == 1, rs.getLong("stored_minutes"), rs.getLong("minutes"),
                        rs.getBigDecimal("stored_calories"), rs.getBigDecimal("calories")),
                day, next, memberId, day.atStartOfDay(), next.atStartOfDay(), memberId);
    }

    long count(LocalDate from, LocalDate to) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM (" + SQL.formatted("") + ") d", Long.class,
                from, to, from.atStartOfDay(), to.atStartOfDay());
        return n == null ? 0 : n;
    }

    private static DerivedValueDiffDto diff(long memberId, LocalDate day, boolean rowExists,
                                            long storedMinutes, long minutes, BigDecimal storedCalories, BigDecimal calories) {
        List<DerivedValueField> fields = new ArrayList<>();
        if (!rowExists || storedMinutes != minutes) {
            fields.add(new DerivedValueField("total_exercise_time", rowExists ? String.valueOf(storedMinutes) : null, String.valueOf(minutes)));
        }
        if (!rowExists || storedCalories.compareTo(calories) != 0) {
            fields.add(new DerivedValueField("total_calories", rowExists ? storedCalories.toPlainString() : null, calories.toPlainString()));
        }
        return new DerivedValueDiffDto(memberId, null, day, fields);
    }
}
