-- 스케줄러 중복 실행 방지 잠금 테이블 (문서 38 D7, 2026-12-02 결정).
--
-- 서버가 둘 이상이 되면 @Scheduled 작업이 서버마다 같이 돈다. ShedLock 이 작업 이름으로 이 테이블에
-- 한 행을 잡아 «지금 이 작업은 한 서버만» 을 보장한다 — global/config/SchedulerLockConfig.java.
-- 모양은 ShedLock(JdbcTemplateLockProvider) 문서의 MySQL 정의 그대로다. 시각은 DB 시계(usingDbTime)를 쓰므로
-- 서버마다 시계가 어긋나도 잠금 만료 판정이 갈리지 않는다.
CREATE TABLE shedlock (
    name       VARCHAR(64)  NOT NULL,
    lock_until TIMESTAMP(3) NOT NULL,
    locked_at  TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    locked_by  VARCHAR(255) NOT NULL,
    PRIMARY KEY (name)
);
