package com.shadowfit.service.jobs;

import com.shadowfit.dto.admin.AdminDailyJobDto;
import com.shadowfit.dto.admin.AdminDailyJobDto.JobDayStatus;
import com.shadowfit.global.observability.DailyJob;
import com.shadowfit.model.jobs.JobRun;
import com.shadowfit.model.jobs.JobRunStatus;
import com.shadowfit.repository.jobs.JobRunRepository;
import com.shadowfit.service.exercise.PoseDataPartitionScheduler;
import com.shadowfit.support.MySqlContainerSupport;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.test.context.ActiveProfiles;

import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** 정기 작업 기록과 다시 돌리기 (#1453). 잠금과 파티션이 얽혀 있어 실제 MySQL 에서 본다. */
@SpringBootTest(properties = {"scheduling.enabled=false", "spring.grpc.server.enabled=false", "shedlock.enabled=true"})
@ActiveProfiles("race")
@DisplayName("정기 작업 실행 기록 (#1453)")
class DailyJobHistoryIntegrationTest extends MySqlContainerSupport {

    /**
     * 오늘 정오에서 시작해 흐르는 시계. 실제 시각을 쓰면 작업 예정 시각 뒤 {@link DailyJobCatchUp#GRACE} 동안만 깨진다 —
     * 메우는 쪽은 10분 전, 기록하는 쪽은 지금을 기준으로 날짜를 정해 하루 어긋난다(2027-01-02 03:34 머지 큐에서 겪음).
     */
    @TestConfiguration
    static class DaytimeClock {
        @Bean
        @Primary
        Clock daytimeClock() {
            ZonedDateTime now = ZonedDateTime.now(ZoneId.of("Asia/Seoul"));
            return Clock.offset(Clock.system(now.getZone()), Duration.between(now, now.toLocalDate().atTime(12, 0).atZone(now.getZone())));
        }
    }

    @Autowired private JobRunRepository repository;
    @Autowired private DailyJobRuns runs;
    @Autowired private DailyJobCatchUp catchUp;
    @Autowired private AdminDailyJobService admin;
    @Autowired private PoseDataPartitionScheduler partition;
    @Autowired private Environment environment;
    @Autowired private ApplicationContext context;
    @Autowired private JdbcTemplate jdbc;

    private LocalDate due;

    @BeforeEach
    @AfterEach
    void clean() {
        repository.deleteAll();
        // 행을 지우면 ShedLock 이 다시 못 잡는다(SchedulerLockTest) — 풀린 상태로만 되돌린다.
        jdbc.update("UPDATE shedlock SET lock_until = NOW(3) - INTERVAL 1 HOUR");
        due = runs.lastDue(DailyJob.POSE_DATA_PARTITION, runs.now().minus(DailyJobCatchUp.GRACE));
    }

    private List<JobRun> partitionRuns() {
        return repository.findByJobNameAndTargetDate(DailyJob.POSE_DATA_PARTITION.jobName(), due);
    }

    private void died() {
        repository.save(new JobRun(DailyJob.POSE_DATA_PARTITION.jobName(), due, runs.now().minusHours(1)));
    }

    @Test
    @DisplayName("도중에 죽은 작업: 잠금이 남아 있으면 기다리고, 풀리면 그날 치를 다시 돌리고 죽은 기록도 남긴다")
    void recoversAfterCrash() {
        partition.checkAndMaintainPartitions();
        repository.deleteAll();
        died();
        jdbc.update("UPDATE shedlock SET lock_until = NOW(3) + INTERVAL 20 MINUTE WHERE name = 'poseDataPartition'");

        catchUp.sweep();
        assertThat(partitionRuns()).extracting(JobRun::getStatus).containsExactly(JobRunStatus.RUNNING);

        jdbc.update("UPDATE shedlock SET lock_until = NOW(3) - INTERVAL 1 SECOND WHERE name = 'poseDataPartition'");
        catchUp.sweep();
        assertThat(partitionRuns()).extracting(JobRun::getStatus)
                .containsExactlyInAnyOrder(JobRunStatus.ABANDONED, JobRunStatus.SUCCESS);
    }

    @Test
    @DisplayName("작업 모두 한 번에 메우고, 다시 불러도 또 돌지 않는다")
    void fillsAllOnce() {
        catchUp.sweep();
        assertThat(repository.findAll()).hasSize(DailyJob.values().length)
                .allSatisfy(r -> assertThat(r.getStatus()).as(r.getJobName() + " " + r.getError()).isEqualTo(JobRunStatus.SUCCESS));
        jdbc.update("UPDATE shedlock SET lock_until = NOW(3) - INTERVAL 1 HOUR");
        catchUp.sweep();
        assertThat(repository.count()).isEqualTo(DailyJob.values().length);
    }

    @Test
    @DisplayName("같은 날짜를 두 번 돌려도 파티션은 그대로다")
    void sameDateTwice() {
        String sql = "SELECT GROUP_CONCAT(partition_name ORDER BY partition_ordinal_position) FROM information_schema.partitions "
                + "WHERE table_schema = DATABASE() AND table_name = 'pose_data'";
        partition.checkAndMaintainPartitions();
        String once = jdbc.queryForObject(sql, String.class);
        jdbc.update("UPDATE shedlock SET lock_until = NOW(3) - INTERVAL 1 HOUR");
        partition.checkAndMaintainPartitions();
        assertThat(jdbc.queryForObject(sql, String.class)).isEqualTo(once);
        assertThat(partitionRuns()).hasSize(2).last().extracting(JobRun::getAffectedCount).isEqualTo(0L);
    }

    @Test
    @DisplayName("실패는 종류만 남기고 예외를 내보내지 않으며, 세 번까지만 다시 한다. 감시 작업은 켜진 뒤 한 번 더 돈다")
    void failureAndLimits() {
        runs.record(DailyJob.POSE_DATA_PARTITION, () -> {
            throw new IllegalStateException("DB 에 남으면 안 되는 문구");
        });
        JobRun failed = partitionRuns().get(0);
        assertThat(failed.getStatus()).isEqualTo(JobRunStatus.FAILED);
        assertThat(failed.getError()).isEqualTo("IllegalStateException");
        assertThat(catchUp.needsRun(DailyJob.POSE_DATA_PARTITION, List.of(failed, failed))).isTrue();
        assertThat(catchUp.needsRun(DailyJob.POSE_DATA_PARTITION, List.of(failed, failed, failed))).isFalse();

        JobRun beforeBoot = new JobRun("x", due, runs.now().minusDays(1));
        beforeBoot.succeed(runs.now(), 0);
        assertThat(catchUp.needsRun(DailyJob.DATA_RULE, List.of(beforeBoot))).isTrue();
        assertThat(catchUp.needsRun(DailyJob.POSE_DATA_PARTITION, List.of(beforeBoot))).isFalse();
    }

    @Test
    @DisplayName("관리자 조회: 죽은 실행, 빠진 날, 기록 전을 구분한다")
    void adminView() {
        JobRun old = new JobRun(DailyJob.POSE_DATA_PARTITION.jobName(), due.minusDays(2), runs.now().minusDays(2));
        old.succeed(runs.now().minusDays(2), 1);
        repository.save(old);
        died();
        AdminDailyJobDto job = admin.recent(7).stream()
                .filter(j -> j.jobName().equals("poseDataPartition")).findFirst().orElseThrow();
        Map<LocalDate, JobDayStatus> byDate = new HashMap<>();
        job.days().forEach(d -> byDate.put(d.date(), d.status()));
        assertThat(byDate).containsEntry(due, JobDayStatus.ABANDONED).containsEntry(due.minusDays(1), JobDayStatus.MISSED)
                .containsEntry(due.minusDays(2), JobDayStatus.SUCCESS).containsEntry(due.minusDays(3), JobDayStatus.UNKNOWN);
    }

    @Test
    @DisplayName("마지막 차례 날짜: 새벽 시각 앞이면 어제, 지나면 오늘")
    void lastDue() {
        LocalDate day = LocalDate.of(2026, 12, 30);
        assertThat(DailyJob.lastDue("0 0 4 * * *", day.atTime(3, 59))).isEqualTo(day.minusDays(1));
        assertThat(DailyJob.lastDue("0 0 4 * * *", day.atTime(4, 0))).isEqualTo(day);
        assertThat(DailyJob.lastDue("0 0 0 * * *", day.atStartOfDay())).isEqualTo(day);
    }

    @Test
    @DisplayName("매일 도는 @Scheduled 는 모두 DailyJob 에 있고, 잠금 이름과 시각이 같다")
    void everyDailyCronIsRegistered() {
        Map<String, String> scheduled = new HashMap<>();
        for (Object bean : context.getBeansOfType(Object.class).values()) {
            for (Method m : AopUtils.getTargetClass(bean).getDeclaredMethods()) {
                Scheduled s = m.getAnnotation(Scheduled.class);
                if (s != null && !s.cron().isEmpty()) {
                    scheduled.put(m.getAnnotation(SchedulerLock.class).name(), environment.resolvePlaceholders(s.cron()));
                }
            }
        }
        Map<String, String> known = new HashMap<>();
        for (DailyJob j : DailyJob.values()) {
            known.put(j.jobName(), environment.resolvePlaceholders(j.cronPlaceholder()));
        }
        assertThat(scheduled).isEqualTo(known);
    }
}
