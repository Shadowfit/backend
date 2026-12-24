-- 1:1 문의 (문서 42). 본인과 관리자만 본다.
--
-- answer            : NULL 이면 답변 대기. 관리자가 다시 답하면 덮어쓴다(마지막 답변만 남는다).
-- answer_read_at    : 회원이 답변을 연 시각. 답이 새로 달리거나 고쳐지면 NULL 로 돌아간다 — 마이페이지 «답변 도착» 의 근거.
-- 탈퇴하면 함께 지워진다(CASCADE).
CREATE TABLE inquiries (
    id             BIGINT        NOT NULL AUTO_INCREMENT,
    member_id      BIGINT        NOT NULL,
    category       VARCHAR(20)   NOT NULL,
    content        VARCHAR(1000) NOT NULL,
    created_at     DATETIME      NOT NULL,
    answer         VARCHAR(1000) NULL,
    answered_at    DATETIME      NULL,
    answered_by    VARCHAR(100)  NULL,
    answer_read_at DATETIME      NULL,
    PRIMARY KEY (id),
    KEY ix_inquiries_member (member_id, id),
    KEY ix_inquiries_answered (answered_at, id),
    CONSTRAINT fk_inquiries_member FOREIGN KEY (member_id) REFERENCES users (id) ON DELETE CASCADE
);
