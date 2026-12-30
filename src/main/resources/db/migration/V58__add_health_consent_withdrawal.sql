-- 탈퇴하지 않고 건강정보 동의만 거두기 (#1512).
--
-- member_consents 의 행은 지우지 않는다 — 거두면 withdrawn_at 을 적는다. 같은 버전에 다시 동의하면 새 행이 쌓여야 하므로
-- UNIQUE 를 «살아 있는 동의는 하나» 로 바꾼다: active 는 살아 있으면 1, 거두면 NULL 이고, UNIQUE 는 NULL 을 서로 다른 값으로 본다.
-- 옛 백엔드로 되돌려도 INSERT 는 DEFAULT 로 active = 1 이 된다.
ALTER TABLE member_consents
    ADD COLUMN withdrawn_at DATETIME NULL,
    ADD COLUMN active BOOLEAN NULL DEFAULT TRUE,
    DROP INDEX uk_member_consent,
    ADD UNIQUE KEY uk_member_consent (member_id, consent_type, version, active);

-- 한 행 = «이 회원은 지금 건강정보 동의를 거둔 상태다». 다시 동의하면 지운다.
-- 동의 기록(member_consents)과 따로 두는 이유: ① 동의 기록이 없는 옛 앱 회원도 거둘 수 있어야 하고
-- ② S3 로 내보내 백업 복원 뒤 다시 부어야 한다(파기 기록 V44 와 같은 길, docs/decisions/erasure-survives-restore.md).
CREATE TABLE health_consent_withdrawals (
    member_id    BIGINT    NOT NULL PRIMARY KEY,
    withdrawn_at TIMESTAMP NOT NULL,
    CONSTRAINT fk_health_withdrawals_member FOREIGN KEY (member_id) REFERENCES users (id) ON DELETE CASCADE
) COMMENT = '건강정보 동의를 거둔 상태인 회원';
