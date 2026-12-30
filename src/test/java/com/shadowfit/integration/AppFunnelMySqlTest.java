package com.shadowfit.integration;

import com.shadowfit.dto.admin.AdminExerciseFunnelDto;
import com.shadowfit.model.appevent.AppFunnelStage;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.repository.appevent.AppEventRepository;
import com.shadowfit.repository.appevent.AppFunnelDailyRepository;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.service.appevent.AppFunnelCounter;
import com.shadowfit.service.appevent.AppFunnelService;
import com.shadowfit.service.member.ConsentService;
import com.shadowfit.support.JobRunRecorders;
import com.shadowfit.support.MySqlContainerSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.shadowfit.model.appevent.AppFunnelStage.CAMERA_CHECK_CANCELLED;
import static com.shadowfit.model.appevent.AppFunnelStage.DEVICE_UNSUPPORTED;
import static com.shadowfit.model.appevent.AppFunnelStage.FIRST_REP;
import static com.shadowfit.model.appevent.AppFunnelStage.HEALTH_NOTICE_CANCELLED;
import static com.shadowfit.model.appevent.AppFunnelStage.OPENED;
import static com.shadowfit.model.appevent.AppFunnelStage.PERMISSION_STOPPED;
import static com.shadowfit.model.appevent.AppFunnelStage.SESSION_STARTED;
import static com.shadowfit.model.appevent.AppFunnelStage.SESSION_START_FAILED;
import static org.assertj.core.api.Assertions.assertThat;

/** 단계별 수, 하루 개수 굳히기, 90일 삭제(#1452). 날짜로 묶고 좌표 표를 읽어 실제 MySQL 에서 본다. */
@SpringBootTest(properties = {"scheduling.enabled=false"})
@ActiveProfiles("race")
@Transactional
@DisplayName("운동 화면에서 멈춘 단계")
class AppFunnelMySqlTest extends MySqlContainerSupport {

    private static final LocalDate TODAY = LocalDate.of(2037, 3, 20);

    @Autowired private AppFunnelCounter counter;
    @Autowired private AppFunnelDailyRepository daily;
    @Autowired private AppEventRepository events;
    @Autowired private ConsentService consents;
    @Autowired private MemberRepository members;
    @Autowired private PlatformTransactionManager tx;
    @Autowired private JdbcTemplate jdbc;

    private Member member;
    private long squat;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM app_events");
        jdbc.update("DELETE FROM app_funnel_daily");
        String name = "fn" + UUID.randomUUID().toString().substring(0, 8);
        member = members.saveAndFlush(Member.builder().username(name).email(name + "@test.invalid").password("x").role(UserRole.USER).build());
        squat = jdbc.queryForObject("SELECT id FROM exercises WHERE code = 'SQUAT'", Long.class);
    }

    private AppFunnelService on(LocalDate day) {
        ZoneId zone = ZoneId.systemDefault();
        return new AppFunnelService(counter, daily, events, consents, JobRunRecorders.NONE, tx,
                Clock.fixed(day.atTime(12, 0).atZone(zone).toInstant(), zone), 90);
    }

    /** {@code "이름"}, {@code "이름:값"} 을 1분 간격으로 넣는다. */
    private void attempt(LocalDateTime at, String... steps) {
        String attempt = UUID.randomUUID().toString();
        for (int i = 0; i < steps.length; i++) {
            String[] s = steps[i].split(":");
            boolean number = s.length > 1 && s[1].matches("\\d+");
            jdbc.update("INSERT INTO app_events (member_id, event_id, attempt_id, name, choice, ref_id, occurred_at, received_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)", member.getId(), UUID.randomUUID().toString(), attempt, s[0],
                    s.length > 1 && !number ? s[1] : null, number ? Long.valueOf(s[1]) : null, at.plusMinutes(i), at.plusMinutes(i));
        }
    }

    private long session(LocalDateTime at, int totalReps) {
        jdbc.update("INSERT INTO exercise_sessions (member_id, exercise_id, start_time, status, total_reps, created_at) "
                + "VALUES (?, ?, ?, 'COMPLETED', ?, ?)", member.getId(), squat, at, totalReps, at);
        return jdbc.queryForObject("SELECT MAX(id) FROM exercise_sessions WHERE member_id = ?", Long.class, member.getId());
    }

    private static Map<AppFunnelStage, Long> nonZero(AdminExerciseFunnelDto dto) {
        return dto.stages().stream().filter(s -> s.attempts() > 0)
                .collect(Collectors.toMap(AdminExerciseFunnelDto.StageCount::stage, AdminExerciseFunnelDto.StageCount::attempts));
    }

    @Test
    @DisplayName("권한 거절 2, 안내 취소 3, 위치 확인 취소 4, 첫 회차 5 를 그대로 센다")
    void countsFurthestStage() {
        LocalDateTime at = TODAY.atTime(9, 0);
        for (int i = 0; i < 2; i++) attempt(at, "exercise_opened:1", "camera_permission_asked", "camera_permission_result:denied");
        for (int i = 0; i < 3; i++) attempt(at, "exercise_opened:1", "start_pressed:1", "health_notice_result:cancelled");
        for (int i = 0; i < 4; i++) attempt(at, "exercise_opened:1", "start_pressed:1", "health_notice_result:accepted", "camera_check_result:cancelled");
        for (int i = 0; i < 5; i++) attempt(at, "exercise_opened:1", "start_pressed:1", "camera_check_result:passed", "session_started:" + session(at.plusSeconds(i), 3));
        assertThat(nonZero(on(TODAY).funnel(1)))
                .isEqualTo(Map.of(PERMISSION_STOPPED, 2L, HEALTH_NOTICE_CANCELLED, 3L, CAMERA_CHECK_CANCELLED, 4L, FIRST_REP, 5L));
    }

    @Test
    @DisplayName("한 번에 되돌아가며 여러 번 해도 가장 멀리 간 단계 하나만 센다. 회차 없는 세션, 좌표만 있는 세션, 남의 세션도 가른다")
    void edges() {
        LocalDateTime at = TODAY.atTime(9, 0);
        attempt(at, "exercise_opened:1", "start_pressed:1", "camera_check_result:cancelled", "start_pressed:1", "session_start_failed:offline");
        attempt(at, "exercise_opened:1", "camera_permission_result:granted", "device_unsupported:too_slow");
        attempt(at, "exercise_opened:1");
        attempt(at, "exercise_opened:1", "session_started:" + session(at, 0));
        long live = session(at.plusSeconds(1), 0); // 진행 중이라 총 횟수가 아직 없다
        jdbc.update("INSERT INTO pose_data (session_id, rep_number, timestamp_sec, joint_coordinates, sync_rate, created_at) "
                + "SELECT id, 1, 0.0, JSON_ARRAY(), 50.00, start_time FROM exercise_sessions WHERE id = ?", live);
        attempt(at, "exercise_opened:1", "session_started:" + live);
        long others = session(at.plusSeconds(2), 9);
        Member other = members.saveAndFlush(Member.builder().username("fnother").email("fnother@test.invalid").password("x").role(UserRole.USER).build());
        jdbc.update("UPDATE exercise_sessions SET member_id = ? WHERE id = ?", other.getId(), others);
        attempt(at, "session_started:" + others);
        assertThat(nonZero(on(TODAY).funnel(1))).isEqualTo(
                Map.of(SESSION_START_FAILED, 1L, DEVICE_UNSUPPORTED, 1L, OPENED, 1L, SESSION_STARTED, 2L, FIRST_REP, 1L));
    }

    @Test
    @DisplayName("자정을 넘긴 것은 시작한 날에 한 번, 늦게 온 것은 다시 세고, 90일이 지난 원본은 지워도 개수는 남는다")
    void settlesAndCleans() {
        LocalDate old = TODAY.minusDays(20);
        attempt(old.atTime(23, 59, 30), "exercise_opened:1", "start_pressed:1", "health_notice_result:cancelled");
        assertThat(on(TODAY).settleAndClean()).isZero();
        assertThat(daily.findAll()).singleElement().satisfies(d -> {
            assertThat(d.getCountedOn()).isEqualTo(old);
            assertThat(d.getStage()).isEqualTo(HEALTH_NOTICE_CANCELLED);
        });

        attempt(TODAY.minusDays(7).atTime(12, 0), "exercise_opened:1"); // 세고 난 뒤 늦게 도착
        on(TODAY).settleAndClean();
        on(TODAY.plusDays(1)).settleAndClean(); // 다시 돌려도 늘지 않는다
        assertThat(daily.count()).isEqualTo(2);
        assertThat(nonZero(on(TODAY).funnel(30))).isEqualTo(Map.of(HEALTH_NOTICE_CANCELLED, 1L, OPENED, 1L));

        assertThat(on(TODAY.plusDays(70)).settleAndClean()).isZero();       // 정확히 90일 전은 아직 둔다
        assertThat(on(TODAY.plusDays(71)).settleAndClean()).isOne(); // 자정 앞의 한 건만
        assertThat(on(TODAY.plusDays(72)).settleAndClean()).isEqualTo(2); // 자정을 넘긴 나머지
        assertThat(nonZero(on(TODAY.plusDays(72)).funnel(365))).isEqualTo(Map.of(HEALTH_NOTICE_CANCELLED, 1L, OPENED, 1L));
    }

    @Test
    @DisplayName("작업이 열흘 넘게 멈췄어도 빠진 날을 메운다")
    void fillsGap() {
        attempt(TODAY.minusDays(40).atTime(9, 0), "exercise_opened:1");
        on(TODAY.minusDays(39)).settleAndClean();
        attempt(TODAY.minusDays(25).atTime(9, 0), "exercise_opened:1", "start_pressed:1");
        on(TODAY).settleAndClean();
        assertThat(daily.findAll()).hasSize(2);
    }

    @Test
    @DisplayName("회원을 지우면 원본도 지워진다(외래 키)")
    void cascade() {
        attempt(TODAY.atTime(9, 0), "exercise_opened:1");
        jdbc.update("DELETE FROM users WHERE id = ?", member.getId());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM app_events", Integer.class)).isZero();
    }
}
