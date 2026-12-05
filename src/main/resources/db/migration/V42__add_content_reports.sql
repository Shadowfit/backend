-- 신고·자동 숨김·관리자 조치 기록 (문서 40 R1·R2·R4, 2026-12-03 결정).
--
-- content_reports     : 신고 한 건. 같은 사람이 같은 대상을 두 번 신고할 수 없다(UNIQUE) — 그래야 «서로 다른 3명» 이 센다.
--                       target_id 는 대상 종류에 따라 group_events.id / event_cheers.id / users.id 다. FK 를 걸 수 없어(다형) 안 건다.
--                       피신고자(target_owner_id)는 FK CASCADE — 탈퇴하면 그 사람에 대한 신고도 남을 이유가 없다.
-- moderation_status   : 글·응원의 검수 상태. NULL=정상, HIDDEN=누적 신고로 자동 숨김(관리자 검토 대기), REMOVED=관리자 삭제.
--                       행을 지우지 않는다 — 관리자가 «복구» 할 수 있어야 해서.
-- moderation_actions  : 관리자 조치 감사 로그(누가·언제·무엇을). ③ 의 정지·해제도 여기에 남는다.
--
-- ⚠️ V41(member_blocks, PR #971)이 먼저 적용돼야 한다 — Flyway outOfOrder 꺼짐.
CREATE TABLE content_reports (
    id              BIGINT       NOT NULL AUTO_INCREMENT,
    reporter_id     BIGINT       NOT NULL,
    target_type     VARCHAR(20)  NOT NULL,
    target_id       BIGINT       NOT NULL,
    target_owner_id BIGINT       NOT NULL,
    reason          VARCHAR(30)  NOT NULL,
    detail          VARCHAR(300) NULL,
    status          VARCHAR(20)  NOT NULL DEFAULT 'OPEN',
    created_at      DATETIME     NOT NULL,
    resolved_at     DATETIME     NULL,
    resolved_by     VARCHAR(100) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_content_reports_reporter_target (reporter_id, target_type, target_id),
    KEY ix_content_reports_target (target_type, target_id, status),
    KEY ix_content_reports_status (status, created_at),
    CONSTRAINT fk_content_reports_reporter FOREIGN KEY (reporter_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT fk_content_reports_owner FOREIGN KEY (target_owner_id) REFERENCES users (id) ON DELETE CASCADE
);

ALTER TABLE group_events ADD COLUMN moderation_status VARCHAR(20) NULL;
ALTER TABLE event_cheers ADD COLUMN moderation_status VARCHAR(20) NULL;

CREATE TABLE moderation_actions (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    admin_email VARCHAR(100) NOT NULL,
    action      VARCHAR(30)  NOT NULL,
    target_type VARCHAR(20)  NOT NULL,
    target_id   BIGINT       NOT NULL,
    reason      VARCHAR(300) NULL,
    created_at  DATETIME     NOT NULL,
    PRIMARY KEY (id),
    KEY ix_moderation_actions_target (target_type, target_id)
);
