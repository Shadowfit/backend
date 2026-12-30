-- 하루 한 번 도는 작업의 실행 기록 (#1453). 백엔드 메모리에만 있던 «언제 돌았고 어떻게 끝났나» 를 재시작 뒤에도 남긴다.
--
-- target_date : 어느 날 치인가(서울 날짜). 낮에 다시 돌려도 새벽 차례의 날짜다.
-- status      : RUNNING / SUCCESS / FAILED / ABANDONED(시작만 있고 끝이 없다 — 도중에 죽었다).
-- error       : 예외 종류만. 메시지에는 회원 정보가 섞일 수 있어 넣지 않는다.
-- 하루 여섯 행 남짓이라(1년 약 2천 행) 지우는 작업은 두지 않는다.
CREATE TABLE job_runs (
    id             BIGINT       NOT NULL AUTO_INCREMENT,
    job_name       VARCHAR(64)  NOT NULL,
    target_date    DATE         NOT NULL,
    status         VARCHAR(20)  NOT NULL,
    started_at     DATETIME(6)  NOT NULL,
    finished_at    DATETIME(6)  NULL,
    affected_count BIGINT       NULL,
    error          VARCHAR(100) NULL,
    PRIMARY KEY (id),
    KEY ix_job_runs_job_date (job_name, target_date)
);
