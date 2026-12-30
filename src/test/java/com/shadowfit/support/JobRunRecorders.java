package com.shadowfit.support;

import com.shadowfit.global.observability.JobRunRecorder;

/** 실행 기록이 관심사가 아닌 시험에서 쓴다. 운영 구현처럼 예외를 밖으로 내보내지 않는다. */
public final class JobRunRecorders {

    public static final JobRunRecorder NONE = (job, body) -> {
        try {
            body.getAsLong();
        } catch (RuntimeException e) {
            // 운영 구현은 «실패» 로 남기고 삼킨다
        }
    };

    private JobRunRecorders() {
    }
}
