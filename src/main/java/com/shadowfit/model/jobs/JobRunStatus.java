package com.shadowfit.model.jobs;

public enum JobRunStatus {
    RUNNING,
    SUCCESS,
    FAILED,
    /** 시작만 있고 끝이 없다 — 도중에 서버가 죽었다. */
    ABANDONED
}
