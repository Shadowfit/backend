package com.shadowfit.global.observability;

import java.util.function.LongSupplier;

/** 정기 작업 한 번의 시작·끝·결과를 남긴다. 구현은 {@code service.jobs.DailyJobRuns}. */
@FunctionalInterface
public interface JobRunRecorder {

    /**
     * {@code body} 를 돌리고 결과를 남긴다. {@code body} 의 예외는 «실패» 로 남기고 밖으로 내보내지 않는다.
     *
     * @param body 처리하거나 찾은 건수를 돌려준다
     */
    void record(DailyJob job, LongSupplier body);
}
