-- 저장해 둔 합계값을 관리자가 다시 계산해 바꾼 기록 (#1410, docs/52-derived-values.md).
-- 바뀐 값 하나에 한 줄. 칼로리는 체중에서 나온 값이라 숫자를 남기지 않는다(before_value·after_value = NULL).
-- 세션을 지우거나 탈퇴하면 함께 지워진다.
CREATE TABLE derived_value_changes (
    id           BIGINT       NOT NULL AUTO_INCREMENT,
    changed_at   DATETIME     NOT NULL,
    changed_by   VARCHAR(100) NOT NULL COMMENT '다시 계산한 관리자 이메일',
    member_id    BIGINT       NOT NULL,
    session_id   BIGINT       NULL COMMENT '세션 값을 바꿨을 때',
    log_date     DATE         NULL COMMENT '일지 합계를 바꿨을 때',
    field        VARCHAR(40)  NOT NULL COMMENT '예: avg_sync_rate, set_3, total_exercise_time',
    before_value VARCHAR(100) NULL,
    after_value  VARCHAR(100) NULL,
    PRIMARY KEY (id),
    KEY ix_derived_value_changes_member (member_id),
    KEY ix_derived_value_changes_session (session_id),
    CONSTRAINT fk_derived_value_changes_member FOREIGN KEY (member_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT fk_derived_value_changes_session FOREIGN KEY (session_id) REFERENCES exercise_sessions(id) ON DELETE CASCADE
);
