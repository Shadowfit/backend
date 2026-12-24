-- 비밀번호 재설정 (문서 41). 메일로 보낸 코드를 회원당 한 줄만 둔다 — 새로 요청하면 덮어써서 옛 코드는 바로 죽는다.
-- 코드는 6자리라 그냥 해시하면 DB 가 새어 나갔을 때 백만 번 만에 풀린다. 비밀번호와 같은 BCrypt 로 저장한다.
CREATE TABLE password_reset_codes (
    member_id  BIGINT       NOT NULL,
    code_hash  VARCHAR(255) NOT NULL,
    expires_at DATETIME     NOT NULL,
    attempts   INT          NOT NULL DEFAULT 0,
    PRIMARY KEY (member_id),
    CONSTRAINT fk_password_reset_codes_member FOREIGN KEY (member_id) REFERENCES users (id) ON DELETE CASCADE
);

-- 비밀번호를 마지막으로 바꾼 시각. 이보다 먼저 발급된 access 토큰은 받지 않는다. NULL = 바꾼 적 없음.
ALTER TABLE users ADD COLUMN credentials_changed_at DATETIME NULL;
