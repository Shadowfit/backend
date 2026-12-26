-- 판정 오류 신고 (이슈 #1309, docs/decisions/verdict-report.md). 회원이 리포트의 회차 하나를 골라 «이 판정이 틀렸어요» 를 보낸다.
--
-- rep_counted·rep_no : 어느 회차인가. rep_counted=1 이면 rep_no 는 인정 회차, 0 이면 미인정 시도 번호다(두 번호는 따로 센다).
-- ai_*               : 보낸 순간의 AI 판정. 뒤에 판정 기준을 바꿔도 무엇을 틀렸다고 했는지 남는다. 관절 좌표는 넣지 않는다.
-- truth              : 관리자가 확인한 정답. NULL 이면 확인 전. 회원의 신고 자체는 정답이 아니다.
-- 회원 열은 없다 — 세션에서 알 수 있다. 운동 기록을 지우거나 탈퇴하면 세션과 함께 지워진다(CASCADE).
CREATE TABLE verdict_reports (
    id               BIGINT       NOT NULL AUTO_INCREMENT,
    session_id       BIGINT       NOT NULL,
    rep_counted      BOOLEAN      NOT NULL,
    rep_no           INT          NOT NULL,
    reason           VARCHAR(20)  NOT NULL,
    ai_good          BOOLEAN      NOT NULL,
    ai_sync_rate     DECIMAL(5,2) NOT NULL,
    ai_knee_angle    DECIMAL(5,2) NULL,
    ai_feedback      VARCHAR(200) NULL,
    ai_reject_reason VARCHAR(32)  NULL,
    created_at       DATETIME     NOT NULL,
    truth            VARCHAR(20)  NULL,
    reviewed_at      DATETIME     NULL,
    reviewed_by      VARCHAR(100) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_verdict_reports_rep (session_id, rep_counted, rep_no),
    KEY ix_verdict_reports_truth (truth, id),
    CONSTRAINT fk_verdict_reports_session FOREIGN KEY (session_id) REFERENCES exercise_sessions (id) ON DELETE CASCADE
);
