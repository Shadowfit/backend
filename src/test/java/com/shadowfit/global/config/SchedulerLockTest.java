package com.shadowfit.global.config;

import com.shadowfit.repository.exercise.SessionRepository;
import com.shadowfit.service.dispatch.OutboxPublisher;
import com.shadowfit.service.outbox.OutboxRetentionCleaner;
import com.shadowfit.service.exercise.PoseDataOrphanMonitor;
import com.shadowfit.service.exercise.PoseDataPartitionScheduler;
import com.shadowfit.service.exercise.SessionTimeoutScheduler;
import com.shadowfit.service.coaching.TrainerConnectionRegistry;
import com.shadowfit.service.report.ReportPoseRecovery;
import com.shadowfit.service.member.MemberPurgeOutboxPublisher;
import com.shadowfit.service.notification.push.PushOutboxPublisher;
import com.shadowfit.service.report.llm.WeeklyReportOutboxPublisher;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.clearInvocations;

/**
 * 스케줄러 중복 실행 방지(ShedLock, 문서 38 D7).
 *
 * <p>기본 테스트 설정은 잠금 테이블이 없어 ShedLock 을 끈다(test application.yml). 여기서는 켜고, 운영 마이그레이션(V38)과 같은
 * 모양의 테이블을 H2 에 만든 뒤 실제 빈(AOP 프록시)을 부른다. 자동 스케줄 실행이 끼어들지 않게 스케줄링은 끈다.
 */
@SpringBootTest(properties = {"shedlock.enabled=true", "scheduling.enabled=false"})
@DisplayName("스케줄러 잠금 — 한 서버만 돈다(D7)")
class SchedulerLockTest {

    @Autowired private JdbcTemplate jdbc;
    @Autowired private SessionTimeoutScheduler sessionTimeoutScheduler;
    @MockitoBean private SessionRepository sessionRepository;

    @BeforeEach
    void lockTable() {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS shedlock (
                    name VARCHAR(64) NOT NULL,
                    lock_until TIMESTAMP(3) NOT NULL,
                    locked_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
                    locked_by VARCHAR(255) NOT NULL,
                    PRIMARY KEY (name))""");
        // 행을 지우지 않는다 — ShedLock 은 한 번 본 잠금 이름의 행이 있다고 기억하고 그 뒤로는 UPDATE 만 한다.
        // 지우면 UPDATE 가 0건이 돼 «잠금을 못 잡음» 으로 건너뛴다(운영은 행을 지우지 않으니 해당 없다).
        // 대신 매번 «아무도 안 쥔» 상태(만료 시각이 과거)로 되돌린다.
        jdbc.update("MERGE INTO shedlock(name, lock_until, locked_at, locked_by) KEY(name) "
                + "VALUES ('sessionTimeout', DATEADD('HOUR', -1, CURRENT_TIMESTAMP(3)), DATEADD('HOUR', -1, CURRENT_TIMESTAMP(3)), 'nobody')");
        clearInvocations(sessionRepository);
    }

    @Test
    @DisplayName("부르면 작업 이름으로 잠금 행을 잡고, 본문이 돈다")
    void takesLockAndRuns() {
        sessionTimeoutScheduler.checkAndTimeoutSessions();

        verify(sessionRepository).findTimeoutCandidatesByStatus(any());
        String holder = jdbc.queryForObject("SELECT locked_by FROM shedlock WHERE name = 'sessionTimeout'", String.class);
        assertThat(holder).as("이 서버가 잠금을 잡았다").isNotEqualTo("nobody");
    }

    @Test
    @DisplayName("다른 서버가 잠금을 쥐고 있으면 본문이 아예 돌지 않는다")
    void skipsWhileAnotherServerHoldsLock() {
        jdbc.update("UPDATE shedlock SET lock_until = DATEADD('HOUR', 1, CURRENT_TIMESTAMP(3)), "
                + "locked_at = CURRENT_TIMESTAMP(3), locked_by = 'other-server' WHERE name = 'sessionTimeout'");

        sessionTimeoutScheduler.checkAndTimeoutSessions();

        verify(sessionRepository, never()).findTimeoutCandidatesByStatus(any());
        String holder = jdbc.queryForObject("SELECT locked_by FROM shedlock WHERE name = 'sessionTimeout'", String.class);
        assertThat(holder).as("남의 잠금을 빼앗지 않는다").isEqualTo("other-server");
    }

    @Test
    @DisplayName("잠금 대상 다섯에는 서로 다른 이름의 잠금이, 발행기·하트비트에는 잠금이 없다")
    void lockCoverage() {
        List<Class<?>> locked = List.of(SessionTimeoutScheduler.class, PoseDataPartitionScheduler.class,
                PoseDataOrphanMonitor.class, OutboxRetentionCleaner.class, ReportPoseRecovery.class);
        Set<String> names = new HashSet<>();
        for (Class<?> c : locked) {
            List<Method> scheduled = scheduledMethods(c);
            assertThat(scheduled).as(c.getSimpleName() + " 의 @Scheduled").isNotEmpty();
            for (Method m : scheduled) {
                SchedulerLock lock = m.getAnnotation(SchedulerLock.class);
                assertThat(lock).as(c.getSimpleName() + "." + m.getName() + " 에 @SchedulerLock").isNotNull();
                assertThat(names.add(lock.name())).as("잠금 이름이 겹치면 서로 다른 작업이 서로를 막는다: " + lock.name()).isTrue();
            }
        }
        // 이미 행 단위로 나눠 잡는(SKIP LOCKED) 발행기와, 서버마다 돌아야 하는 하트비트는 잠그면 안 된다.
        for (Class<?> c : List.of(OutboxPublisher.class, WeeklyReportOutboxPublisher.class, PushOutboxPublisher.class,
                MemberPurgeOutboxPublisher.class, TrainerConnectionRegistry.class)) {
            for (Method m : scheduledMethods(c)) {
                assertThat(m.getAnnotation(SchedulerLock.class)).as(c.getSimpleName() + "." + m.getName()).isNull();
            }
        }
    }

    private static List<Method> scheduledMethods(Class<?> c) {
        List<Method> out = new ArrayList<>();
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            Arrays.stream(k.getDeclaredMethods()).filter(m -> m.isAnnotationPresent(Scheduled.class)).forEach(out::add);
        }
        return out;
    }
}
