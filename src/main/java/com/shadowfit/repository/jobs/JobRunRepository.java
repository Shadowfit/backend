package com.shadowfit.repository.jobs;

import com.shadowfit.model.jobs.JobRun;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

public interface JobRunRepository extends JpaRepository<JobRun, Long> {

    List<JobRun> findByJobNameAndTargetDate(String jobName, LocalDate targetDate);

    List<JobRun> findByTargetDateGreaterThanEqualOrderById(LocalDate from);

    @Query("select min(r.targetDate) from JobRun r where r.jobName = :jobName")
    LocalDate findFirstDate(@Param("jobName") String jobName);

    /** 새 실행이 잠금을 잡았는데 «실행 중» 인 행은 앞선 실행이 죽었거나 잠금 시간보다 오래 멈춘 것이다(#1562). «죽음» 으로 바꾼다. */
    @Modifying
    @Transactional
    @Query("update JobRun r set r.status = com.shadowfit.model.jobs.JobRunStatus.ABANDONED "
            + "where r.jobName = :jobName and r.status = com.shadowfit.model.jobs.JobRunStatus.RUNNING")
    int abandonUnfinished(@Param("jobName") String jobName);
}
