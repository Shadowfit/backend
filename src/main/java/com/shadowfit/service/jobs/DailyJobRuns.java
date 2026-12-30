package com.shadowfit.service.jobs;

import com.shadowfit.global.observability.DailyJob;
import com.shadowfit.global.observability.JobRunRecorder;
import com.shadowfit.model.jobs.JobRun;
import com.shadowfit.repository.jobs.JobRunRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * 하루 한 번 도는 작업의 실행 기록을 {@code job_runs} 에 남긴다 (#1453).
 *
 * <p>ShedLock 잠금 <b>안에서</b> 부른다. 그래서 잠금 때문에 건너뛴 호출은 행을 만들지 않고, 앞선 «실행 중» 행은 죽은 것으로 볼 수 있다.
 * 기록을 못 남겨도 작업은 돈다 — 파티션 정리는 개인정보 파기라 기록보다 먼저다.
 */
@Slf4j
@Service
public class DailyJobRuns implements JobRunRecorder {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final JobRunRepository repository;
    private final Environment environment;
    private final Clock clock;

    public DailyJobRuns(JobRunRepository repository, Environment environment, Clock clock) {
        this.repository = repository;
        this.environment = environment;
        this.clock = clock;
    }

    @Override
    public void record(DailyJob job, LongSupplier body) {
        JobRun run = start(job);
        long affected;
        try {
            affected = body.getAsLong();
        } catch (Exception e) {
            log.error("정기 작업 실패 — {}", job.jobName(), e);
            finish(run, r -> r.fail(now(), e.getClass().getSimpleName()));
            return;
        }
        finish(run, r -> r.succeed(now(), affected));
    }

    /** {@code at} 까지 시각이 된 이 작업의 가장 최근 날짜. */
    LocalDate lastDue(DailyJob job, LocalDateTime at) {
        return DailyJob.lastDue(environment.resolveRequiredPlaceholders(job.cronPlaceholder()), at);
    }

    LocalDateTime now() {
        return LocalDateTime.now(clock.withZone(SEOUL));
    }

    private JobRun start(DailyJob job) {
        try {
            int dead = repository.abandonUnfinished(job.jobName());
            if (dead > 0) {
                log.warn("정기 작업 {} 의 앞선 실행 {}건이 끝을 남기지 못했다 — 도중에 죽은 것으로 적는다", job.jobName(), dead);
            }
            LocalDateTime now = now();
            return repository.save(new JobRun(job.jobName(), lastDue(job, now), now));
        } catch (RuntimeException e) {
            log.error("정기 작업 시작을 기록하지 못했다 — 작업은 돌린다: {}", job.jobName(), e);
            return null;
        }
    }

    private void finish(JobRun run, Consumer<JobRun> result) {
        if (run == null) {
            return;
        }
        try {
            result.accept(run);
            repository.save(run);
        } catch (RuntimeException e) {
            log.error("정기 작업 끝을 기록하지 못했다 — {}", run.getJobName(), e);
        }
    }
}
