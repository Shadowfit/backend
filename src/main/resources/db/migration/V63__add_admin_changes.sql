-- 관리자 웹에서 바꾼 판정 설정의 이력 (#1474, docs/46-change-history.md).
-- 지금 값은 exercises 에 있지만 언제 누가 무엇에서 바꿨는지는 로그에만 있었고, 로그는 14일 뒤 지워진다.
-- 종목을 지워도 이력은 남아야 해서 FK 를 두지 않는다.
CREATE TABLE admin_changes (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    changed_at  DATETIME     NOT NULL,
    changed_by  VARCHAR(100) NULL COMMENT '바꾼 관리자 이메일. NULL = 관리자 요청 밖에서 바뀜',
    exercise_id BIGINT       NOT NULL,
    summary     VARCHAR(300) NOT NULL COMMENT '무엇을 무엇으로. 예: 스쿼트 판정 기준 80/60 → 85/60',
    reason      VARCHAR(300) NULL COMMENT '이유. NULL = 아직 안 적음(급하게 바꾼 것)',
    PRIMARY KEY (id),
    KEY ix_admin_changes_at (changed_at)
);
