-- 공지사항 (문서 43). 관리자가 쓰고 로그인한 회원이 읽는다.
--
-- published_at : NULL 이면 초안이거나 내린 글 — 회원에게 안 보인다. 다시 게시하면 그때 시각으로 바뀐다.
-- pinned       : 목록 맨 위에 둔다.
CREATE TABLE notices (
    id           BIGINT        NOT NULL AUTO_INCREMENT,
    title        VARCHAR(100)  NOT NULL,
    content      VARCHAR(2000) NOT NULL,
    pinned       BOOLEAN       NOT NULL DEFAULT FALSE,
    published_at DATETIME      NULL,
    created_at   DATETIME      NOT NULL,
    updated_at   DATETIME      NOT NULL,
    updated_by   VARCHAR(100)  NOT NULL,
    PRIMARY KEY (id)
);
