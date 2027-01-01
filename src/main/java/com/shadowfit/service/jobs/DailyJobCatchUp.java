package com.shadowfit.service.jobs;

import com.shadowfit.global.observability.CorrelationIds;
import com.shadowfit.global.observability.DailyJob;
import com.shadowfit.global.observability.DataRuleMonitor;
import com.shadowfit.global.observability.JudgementDriftMonitor;
import com.shadowfit.global.observability.OrphanFileMonitor;
import com.shadowfit.model.jobs.JobRun;
import com.shadowfit.model.jobs.JobRunStatus;
import com.shadowfit.repository.jobs.JobRunRepository;
import com.shadowfit.service.appevent.AppFunnelService;
import com.shadowfit.service.audit.DerivedValueMonitor;
import com.shadowfit.service.exercise.PoseDataOrphanMonitor;
import com.shadowfit.service.exercise.PoseDataPartitionScheduler;
import com.shadowfit.service.member.ErasureReplayService;
import com.shadowfit.service.member.HealthWithdrawalReplayService;
import com.shadowfit.service.report.ReportPoseRecovery;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 돌 시각이 지났는데 성공 기록이 없는 정기 작업을 다시 돌린다 (#1453).
 *
 * <p>켜질 때 한 번이 아니라 <b>10분마다</b> 본다. 도중에 죽은 작업은 잠금이 최대 30분 남아 있어, 켜지자마자 부르면 건너뛰기 때문이다
 * (A7 실험). 작업은 하나씩 차례로 돌려 켜진 직후 DB 에 몰리지 않게 한다.
 *
 * <p>계속 실패하는 작업을 하루 종일 되풀이하지 않도록 날짜마다 {@value #MAX_ATTEMPTS}번까지만 한다. 그 뒤는 다음 날 새벽 차례와
 * {@link DataRuleMonitor} 의 {@code daily_job_missed} 알람이 맡는다.
 *
 * <p>Claude 선택(사용자 미확정): 10분 간격, 켜지고 3분 뒤 시작, 세 번까지, 하루 최대 10행.
 */
@Slf4j
@Service
public class DailyJobCatchUp {

    static final int MAX_ATTEMPTS = 3;
    /** 배포가 잦은 날 감시 작업이 켜질 때마다 도는 것의 상한. */
    static final int MAX_RUNS_PER_DATE = 10;
    /** 제시간에 도는 실행과 겹치지 않게 기다리는 시간. */
    static final Duration GRACE = Duration.ofMinutes(10);

    private final JobRunRepository repository;
    private final DailyJobRuns runs;
    private final LocalDateTime bootedAt;
    /** 값은 프록시의 메서드다 — 부르면 ShedLock 잠금을 거친다. 순서는 {@link DailyJob} 의 순서(새벽에 도는 순서)다. */
    private final Map<DailyJob, Runnable> jobs = new EnumMap<>(DailyJob.class);

    public DailyJobCatchUp(JobRunRepository repository, DailyJobRuns runs,
                           ReportPoseRecovery reportPoseRecovery, PoseDataPartitionScheduler partitionScheduler,
                           PoseDataOrphanMonitor poseDataOrphanMonitor, ErasureReplayService erasureReplayService,
                           HealthWithdrawalReplayService healthWithdrawalReplayService,
                           DataRuleMonitor dataRuleMonitor, OrphanFileMonitor orphanFileMonitor,
                           JudgementDriftMonitor judgementDriftMonitor, AppFunnelService appFunnelService,
                           DerivedValueMonitor derivedValueMonitor) {
        this.repository = repository;
        this.runs = runs;
        this.bootedAt = runs.now();
        jobs.put(DailyJob.REPORT_POSE_RECOVERY, reportPoseRecovery::daily);
        jobs.put(DailyJob.POSE_DATA_PARTITION, partitionScheduler::checkAndMaintainPartitions);
        jobs.put(DailyJob.POSE_DATA_ORPHAN, poseDataOrphanMonitor::refresh);
        jobs.put(DailyJob.APP_FUNNEL, appFunnelService::daily);
        jobs.put(DailyJob.ERASURE_REPLAY, erasureReplayService::daily);
        jobs.put(DailyJob.HEALTH_WITHDRAWAL_REPLAY, healthWithdrawalReplayService::daily);
        jobs.put(DailyJob.DATA_RULE, dataRuleMonitor::refresh);
        jobs.put(DailyJob.ORPHAN_FILE, orphanFileMonitor::refresh);
        jobs.put(DailyJob.JUDGEMENT_DRIFT, judgementDriftMonitor::refresh);
        jobs.put(DailyJob.DERIVED_VALUE, derivedValueMonitor::refresh);
    }

    @Scheduled(fixedDelayString = "${daily-job.catch-up.interval-minutes:10}m",
               initialDelayString = "${daily-job.catch-up.initial-delay-minutes:3}m")
    public void sweep() {
        try (CorrelationIds.Scope tick = CorrelationIds.startTask("daily-job-catch-up")) {
            jobs.forEach((job, run) -> {
                try {
                    LocalDate due = runs.lastDue(job, runs.now().minus(GRACE));
                    if (needsRun(job, repository.findByJobNameAndTargetDate(job.jobName(), due))) {
                        log.info("정기 작업을 다시 돌린다 — {} ({} 치)", job.jobName(), due);
                        run.run();
                    }
                } catch (RuntimeException e) {
                    log.error("빠진 정기 작업 확인 실패 — {}", job.jobName(), e);
                }
            });
        }
    }

    boolean needsRun(DailyJob job, List<JobRun> ofDate) {
        if (ofDate.size() >= MAX_RUNS_PER_DATE) {
            return false;
        }
        List<JobRun> relevant = job.refreshAfterRestart()
                ? ofDate.stream().filter(r -> !r.getStartedAt().isBefore(bootedAt)).toList()
                : ofDate;
        return relevant.size() < MAX_ATTEMPTS
                && relevant.stream().noneMatch(r -> r.getStatus() == JobRunStatus.SUCCESS);
    }
}
