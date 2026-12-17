-- 파기 기록(tombstone) — 탈퇴한 회원이 백업 복원으로 되살아나지 않게 한다 (docs/decisions/erasure-survives-restore.md).
--
-- 덤프·binlog 는 30일 보관된다. 그 사이 이전 덤프로 복원하면 덤프 뒤에 탈퇴한 회원이 다시 생긴다(개인정보보호법 제21조 파기와 충돌).
-- 덤프에서 한 사람만 골라 지울 수는 없으므로, 탈퇴할 때 «누구를 지웠나» 를 남기고 그 기록을 DB 밖(S3)으로 내보내 둔다.
-- 복원 뒤 이 표에 기록을 다시 붓고, 백엔드가 기동 때 되살아난 회원을 탈퇴와 같은 길로 다시 지운다.
--
-- 개인정보를 담지 않는다 — 이메일·이름 없이 회원 id 와 가입 시각만. 가입 시각은 «같은 id 의 다른 사람» 을 지우지 않기 위해서다
-- (복원하면 AUTO_INCREMENT 가 되돌아가 새 가입자가 지워진 회원의 id 를 받을 수 있다).
CREATE TABLE member_erasures (
    member_id         BIGINT    NOT NULL,
    member_created_at TIMESTAMP NULL,      -- users.created_at 그대로(옛 행은 NULL 일 수 있다)
    erased_at         TIMESTAMP NOT NULL,
    PRIMARY KEY (member_id),
    KEY idx_member_erasures_erased_at (erased_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;
