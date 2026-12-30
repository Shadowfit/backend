package com.shadowfit.model.jobs;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 정기 작업 실행 한 번 (V58, #1453). 같은 날짜를 다시 돌리면 행이 하나 더 생긴다. */
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "job_runs", indexes = @Index(name = "ix_job_runs_job_date", columnList = "job_name, target_date"))
public class JobRun {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "job_name", nullable = false, length = 64)
    private String jobName;

    @Column(name = "target_date", nullable = false)
    private LocalDate targetDate;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private JobRunStatus status;

    @Column(name = "started_at", nullable = false)
    private LocalDateTime startedAt;

    @Column(name = "finished_at")
    private LocalDateTime finishedAt;

    @Column(name = "affected_count")
    private Long affectedCount;

    /** 예외 종류만. 메시지에는 회원 정보가 섞일 수 있어 남기지 않는다. */
    @Column(length = 100)
    private String error;

    public JobRun(String jobName, LocalDate targetDate, LocalDateTime startedAt) {
        this.jobName = jobName;
        this.targetDate = targetDate;
        this.startedAt = startedAt;
        this.status = JobRunStatus.RUNNING;
    }

    public void succeed(LocalDateTime at, long affected) {
        this.status = JobRunStatus.SUCCESS;
        this.finishedAt = at;
        this.affectedCount = affected;
    }

    public void fail(LocalDateTime at, String errorType) {
        this.status = JobRunStatus.FAILED;
        this.finishedAt = at;
        this.error = errorType.length() > 100 ? errorType.substring(0, 100) : errorType;
    }
}
