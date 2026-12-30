-- 문의의 원인과 처리 시간 (#1472, 문서 42 7절). 회원에게는 보이지 않는다.
-- first_answered_at 은 처음 답한 시각이다. answered_at 은 답을 고칠 때마다 바뀌어 걸린 시간을 잴 수 없다.
-- 이 표가 생기기 전에 답한 문의는 처음 답한 시각을 알 수 없어 NULL 로 둔다.
ALTER TABLE inquiries
    ADD COLUMN cause             VARCHAR(20) NULL COMMENT '관리자가 고른 원인(InquiryCause). NULL = 아직 안 고름',
    ADD COLUMN issue_number      INT         NULL COMMENT '이어진 GitHub 이슈 번호',
    ADD COLUMN first_answered_at DATETIME    NULL COMMENT '처음 답한 시각',
    ADD COLUMN resolved_at       DATETIME    NULL COMMENT '원인이 해결된 시각. NULL = 아직',
    ADD KEY ix_inquiries_created (created_at);
