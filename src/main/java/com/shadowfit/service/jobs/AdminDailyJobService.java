package com.shadowfit.service.jobs;

import com.shadowfit.dto.admin.AdminDailyJobDto;
import com.shadowfit.dto.admin.AdminDailyJobDto.JobDay;
import com.shadowfit.dto.admin.AdminDailyJobDto.JobDayStatus;
import com.shadowfit.global.observability.DailyJob;
import com.shadowfit.model.jobs.JobRun;
import com.shadowfit.model.jobs.JobRunStatus;
import com.shadowfit.repository.jobs.JobRunRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;

@Service
@RequiredArgsConstructor
public class AdminDailyJobService {

    static final int MAX_DAYS = 31;

    private final JobRunRepository repository;
    private final DailyJobRuns runs;

    @Transactional(readOnly = true)
    public List<AdminDailyJobDto> recent(int days) {
        int count = Math.clamp(days, 1, MAX_DAYS);
        LocalDateTime now = runs.now();
        LocalDate today = now.toLocalDate();
        List<JobRun> all = repository.findByTargetDateGreaterThanEqualOrderById(today.minusDays(count - 1L));
        return Arrays.stream(DailyJob.values()).map(job -> {
            LocalDate first = repository.findFirstDate(job.jobName());
            LocalDate due = runs.lastDue(job, now);
            List<JobDay> result = IntStream.range(0, count).mapToObj(today::minusDays)
                    .map(date -> day(date, first, due, now, all.stream()
                            .filter(r -> r.getJobName().equals(job.jobName()) && r.getTargetDate().equals(date)).toList()))
                    .toList();
            return new AdminDailyJobDto(job.jobName(), job.label(), result);
        }).toList();
    }

    private static JobDay day(LocalDate date, LocalDate first, LocalDate due, LocalDateTime now, List<JobRun> ofDate) {
        if (ofDate.isEmpty()) {
            JobDayStatus status = date.isAfter(due) ? JobDayStatus.WAITING
                    : first == null || date.isBefore(first) ? JobDayStatus.UNKNOWN : JobDayStatus.MISSED;
            return new JobDay(date, status, 0, null, null, null, null);
        }
        JobRun shown = ofDate.stream().filter(r -> r.getStatus() == JobRunStatus.SUCCESS)
                .reduce((a, b) -> b).orElse(ofDate.get(ofDate.size() - 1));
        // 다시 돌릴 차례가 오기 전이라 아직 «실행 중» 으로 남아 있어도, 잠금 시간을 넘겼으면 죽은 것이다.
        boolean dead = shown.getStatus() == JobRunStatus.RUNNING
                && shown.getStartedAt().isBefore(now.minus(DailyJob.DEAD_AFTER));
        return new JobDay(date, dead ? JobDayStatus.ABANDONED : JobDayStatus.valueOf(shown.getStatus().name()), ofDate.size(),
                shown.getAffectedCount(), shown.getStartedAt(), shown.getFinishedAt(), shown.getError());
    }
}
