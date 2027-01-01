-- 구글·카카오 로그인 (docs/decisions/oauth-implementation-considerations.md §9).
-- 소셜로만 가입한 회원은 비밀번호가 없다 — «임의의 값» 을 넣지 않고 NULL 로 둔다.
ALTER TABLE users MODIFY password VARCHAR(255) NULL;

CREATE TABLE social_accounts (
    id               BIGINT       NOT NULL AUTO_INCREMENT,
    member_id        BIGINT       NOT NULL,
    provider         VARCHAR(20)  NOT NULL COMMENT 'GOOGLE / KAKAO',
    provider_user_id VARCHAR(255) NOT NULL COMMENT '제공자가 준 회원 식별자(구글 sub, 카카오 회원번호)',
    created_at       DATETIME     NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_social_provider_user (provider, provider_user_id),
    UNIQUE KEY uk_social_member_provider (member_id, provider),
    CONSTRAINT fk_social_member FOREIGN KEY (member_id) REFERENCES users (id) ON DELETE CASCADE
);
