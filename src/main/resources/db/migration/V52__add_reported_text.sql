-- 신고 당시 응원 문구(사용자 결정 2026-12-25). 작성자가 응원을 지우거나 고치면 관리자가 무엇이 신고됐는지 볼 수 없었다.
--
-- 신고 행에 붙어 있으므로 작성자나 신고자가 탈퇴하면 외래키 CASCADE 로 같이 지워진다.
-- 응원(event_cheers.message)과 같은 길이. 글·회원 신고는 NULL.
ALTER TABLE content_reports ADD COLUMN reported_text VARCHAR(100) NULL;

-- 이미 들어온 신고는 지금 남아 있는 문구라도 옮겨 둔다. 이미 지워진 응원은 되살릴 수 없다.
UPDATE content_reports r
  JOIN event_cheers c ON c.id = r.target_id
   SET r.reported_text = c.message
 WHERE r.target_type = 'CHEER'
   AND r.reported_text IS NULL;
