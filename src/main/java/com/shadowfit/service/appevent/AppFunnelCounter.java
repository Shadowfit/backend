package com.shadowfit.service.appevent;

import com.shadowfit.model.appevent.AppFunnelStage;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.EnumMap;
import java.util.Map;
import java.util.TreeMap;

import static com.shadowfit.model.appevent.AppFunnelStage.CAMERA_CHECK_CANCELLED;
import static com.shadowfit.model.appevent.AppFunnelStage.CAMERA_CHECK_DONE;
import static com.shadowfit.model.appevent.AppFunnelStage.DEVICE_UNSUPPORTED;
import static com.shadowfit.model.appevent.AppFunnelStage.FIRST_REP;
import static com.shadowfit.model.appevent.AppFunnelStage.HEALTH_NOTICE_CANCELLED;
import static com.shadowfit.model.appevent.AppFunnelStage.OPENED;
import static com.shadowfit.model.appevent.AppFunnelStage.PERMISSION_GRANTED;
import static com.shadowfit.model.appevent.AppFunnelStage.PERMISSION_STOPPED;
import static com.shadowfit.model.appevent.AppFunnelStage.SESSION_STARTED;
import static com.shadowfit.model.appevent.AppFunnelStage.SESSION_START_FAILED;
import static com.shadowfit.model.appevent.AppFunnelStage.START_PRESSED;

/** 원본 이벤트에서 하루 개수를 센다. 한 번 연 것({@code attempt_id})은 처음 남은 날에, 가장 멀리 간 단계 하나로만 센다. */
@Component
@RequiredArgsConstructor
public class AppFunnelCounter {

    /**
     * 첫 회차는 앱이 아니라 서버 기록으로 본다. 좌표가 저장돼 있거나(진행 중이거나 중간에 끊긴 운동) 총 횟수가 있으면 센 것이다.
     * {@code created_at = start_time} 은 좌표 표의 파티션을 특정하는 조건이다(PoseDataRepository 주석).
     */
    private static final String SQL = """
            SELECT a.counted_on, a.stage_no, COUNT(*)
              FROM (SELECT CAST(MIN(x.occurred_at) AS DATE) AS counted_on, MAX(x.stage_no) AS stage_no
                      FROM (SELECT e.member_id, e.attempt_id, e.occurred_at,
                                   CASE e.name
                                     WHEN 'camera_permission_asked'  THEN %d
                                     WHEN 'camera_permission_result' THEN CASE e.choice WHEN 'granted' THEN %d ELSE %d END
                                     WHEN 'device_unsupported'       THEN %d
                                     WHEN 'start_pressed'            THEN %d
                                     WHEN 'health_notice_result'     THEN CASE e.choice WHEN 'cancelled' THEN %d ELSE %d END
                                     WHEN 'camera_check_result'      THEN CASE e.choice WHEN 'cancelled' THEN %d ELSE %d END
                                     WHEN 'session_start_failed'     THEN %d
                                     WHEN 'session_started'          THEN
                                          CASE WHEN s.total_reps > 0 OR EXISTS (SELECT 1 FROM pose_data p
                                                 WHERE p.session_id = s.id AND p.created_at = s.start_time)
                                               THEN %d ELSE %d END
                                     ELSE %d END AS stage_no
                              FROM app_events e
                              LEFT JOIN exercise_sessions s
                                     ON e.name = 'session_started' AND s.id = e.ref_id AND s.member_id = e.member_id
                             WHERE e.occurred_at >= ? AND e.occurred_at < ?) x
                     GROUP BY x.member_id, x.attempt_id) a
             GROUP BY a.counted_on, a.stage_no
            """.formatted(PERMISSION_STOPPED.ordinal(), PERMISSION_GRANTED.ordinal(), PERMISSION_STOPPED.ordinal(),
            DEVICE_UNSUPPORTED.ordinal(), START_PRESSED.ordinal(), HEALTH_NOTICE_CANCELLED.ordinal(), START_PRESSED.ordinal(),
            CAMERA_CHECK_CANCELLED.ordinal(), CAMERA_CHECK_DONE.ordinal(), SESSION_START_FAILED.ordinal(),
            FIRST_REP.ordinal(), SESSION_STARTED.ordinal(), OPENED.ordinal());

    private final JdbcTemplate jdbc;

    /** {@code from}~{@code to}(둘 다 포함). 자정을 넘긴 것이 둘로 세어지지 않게 앞뒤로 하루씩 더 읽고 버린다. */
    public Map<LocalDate, Map<AppFunnelStage, Long>> count(LocalDate from, LocalDate to) {
        Map<LocalDate, Map<AppFunnelStage, Long>> days = new TreeMap<>();
        jdbc.query(SQL, rs -> {
            LocalDate day = rs.getDate(1).toLocalDate();
            if (!day.isBefore(from) && !day.isAfter(to)) {
                days.computeIfAbsent(day, k -> new EnumMap<>(AppFunnelStage.class))
                        .merge(AppFunnelStage.values()[rs.getInt(2)], rs.getLong(3), Long::sum);
            }
        }, Timestamp.valueOf(from.minusDays(1).atStartOfDay()), Timestamp.valueOf(to.plusDays(2).atStartOfDay()));
        return days;
    }
}
