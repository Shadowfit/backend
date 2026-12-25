-- 숨김·삭제된 응원을 작성자가 지운 표시. 행을 지우면 숨김도 같이 사라져, 다시 쓴 응원이 모두에게 보였다(2026-12-26).
-- 정상 응원은 지금처럼 행을 지우므로 이 값이 TRUE 인 행은 moderation_status 가 항상 있다.
ALTER TABLE event_cheers ADD COLUMN withdrawn BOOLEAN NOT NULL DEFAULT FALSE;
