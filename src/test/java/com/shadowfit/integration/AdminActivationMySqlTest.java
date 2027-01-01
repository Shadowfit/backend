package com.shadowfit.integration;

import com.shadowfit.dto.admin.AdminActivationWeekDto;
import com.shadowfit.model.exercise.Exercise;
import com.shadowfit.model.exercise.Session;
import com.shadowfit.model.exercise.Status;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.repository.exercise.ExercisesRepository;
import com.shadowfit.repository.exercise.SessionRepository;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.support.MySqlContainerSupport;
import com.shadowfit.service.admin.AdminActivationService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/** 날짜로 묶는 집계라 실제 MySQL 에서 본다. API 경로와 권한은 {@link AdminConsoleIntegrationTest}. */
@SpringBootTest(properties = {"scheduling.enabled=false", "spring.grpc.server.enabled=false"})
@ActiveProfiles("race")
@Transactional
@DisplayName("관리자 — 가입 → 첫 운동 → 7일 재방문")
class AdminActivationMySqlTest extends MySqlContainerSupport {

    // 먼 미래로 잡아 다른 시험이 남긴 회원이 집계에 섞이지 않게 한다(TIMESTAMP 한계인 2038 년 전). 2037-06-17 은 수요일.
    private static final LocalDate TODAY = LocalDate.of(2037, 6, 17);
    private static final LocalDate THIS_WEEK = LocalDate.of(2037, 6, 15);
    private static final AtomicInteger N = new AtomicInteger();

    @Autowired private EntityManager em;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private MemberRepository members;
    @Autowired private SessionRepository sessions;
    @Autowired private ExercisesRepository exercises;

    private AdminActivationService service;
    private Exercise squat;

    @BeforeEach
    void setUp() {
        ZoneId zone = ZoneId.systemDefault();
        Instant now = TODAY.atTime(12, 0).atZone(zone).toInstant();
        service = new AdminActivationService(em, Clock.fixed(now, zone));
        squat = exercises.findAll().stream().filter(e -> "SQUAT".equals(e.getCode())).findFirst().orElseThrow();
    }

    private Member join(LocalDate day, UserRole role) {
        String name = "act" + N.incrementAndGet();
        Member m = members.saveAndFlush(Member.builder().username(name).email(name + "@test.invalid").password("x").role(role).build());
        jdbc.update("UPDATE users SET created_at = ? WHERE id = ?", day.atTime(23, 59, 59), m.getId());
        return m;
    }

    private Member join(LocalDate day) {
        return join(day, UserRole.USER);
    }

    private void workout(Member m, LocalDateTime at, Status status, int reps) {
        sessions.saveAndFlush(Session.builder().member(m).exercise(squat).startTime(at).status(status).totalReps(reps).difficultyLevel(1).build());
    }

    private static AdminActivationWeekDto week(LocalDate start, long joined, long started, long completed, long due, long returned) {
        return new AdminActivationWeekDto(start, joined, started, completed, due, returned);
    }

    @Test
    @DisplayName("단계마다 세고, 가입이 없는 주는 0 으로 채운다")
    void funnel() {
        LocalDate day = THIS_WEEK.minusWeeks(2); // 월요일 가입
        join(day);
        workout(join(day), day.atTime(9, 0), Status.FAILED, 3);
        workout(join(day), day.atTime(9, 0), Status.COMPLETED, 0); // 측정된 것이 없는 완료는 시작만 한 것
        workout(join(day.plusDays(6)), day.plusDays(6).atTime(9, 0), Status.COMPLETED, 10); // 일요일도 같은 주
        join(day, UserRole.ADMIN);

        assertThat(service.weekly(3)).containsExactly(
                week(THIS_WEEK, 0, 0, 0, 0, 0),
                week(THIS_WEEK.minusWeeks(1), 0, 0, 0, 0, 0),
                week(day, 4, 3, 1, 1, 0));
    }

    @Test
    @DisplayName("재방문은 첫 완료 다음 날부터 7일째까지다")
    void returnWindow() {
        LocalDate day = THIS_WEEK.minusWeeks(4);
        for (int later : new int[]{0, 1, 7, 8}) {
            Member m = join(day);
            workout(m, day.atTime(9, 0), Status.COMPLETED, 10);
            workout(m, day.plusDays(later).atTime(20, 0), Status.CANCELLED, 0);
        }
        // 1일 뒤와 7일 뒤만 돌아온 것이다(같은 날과 8일 뒤는 아니다).
        assertThat(service.weekly(5).getLast()).isEqualTo(week(day, 4, 4, 4, 4, 2));
    }

    @Test
    @DisplayName("첫 완료 뒤 7일이 안 지난 회원은 돌아왔어도 재방문 계산에서 뺀다")
    void notDueYet() {
        LocalDate day = THIS_WEEK.minusWeeks(1);
        Member due = join(day);
        workout(due, TODAY.minusDays(8).atTime(9, 0), Status.COMPLETED, 10);
        workout(due, TODAY.minusDays(1).atTime(9, 0), Status.COMPLETED, 10);
        Member early = join(day);
        workout(early, TODAY.minusDays(7).atTime(9, 0), Status.COMPLETED, 10); // 오늘이 7일째 — 아직 끝나지 않았다
        workout(early, TODAY.minusDays(1).atTime(9, 0), Status.COMPLETED, 10);

        assertThat(service.weekly(2).getLast()).isEqualTo(week(day, 2, 2, 2, 1, 1));
    }

    @Test
    @DisplayName("주 수는 1~26 으로 자른다")
    void clampsWeeks() {
        assertThat(service.weekly(0)).hasSize(1);
        List<AdminActivationWeekDto> most = service.weekly(100);
        assertThat(most).hasSize(26);
        assertThat(most.getFirst().weekStart()).isEqualTo(THIS_WEEK);
    }
}
