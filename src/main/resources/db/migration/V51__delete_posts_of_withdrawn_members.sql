-- 이미 탈퇴한 회원의 운동 완료·공유 글을 지운다 — payload 에 닉네임이 남아 있다(사용자 결정 2026-12-25).
--
-- 2026-11-19(#860) 전에는 탈퇴해도 글을 안 지웠고, 외래키(ON DELETE SET NULL)가 sender_id 만 비웠다. 이 두 종류는 서버가 항상
-- 작성자를 넣어 만들므로 sender_id 가 NULL 이면 작성자가 탈퇴한 글이다. 앱에서 회원이 보낸 다른 종류의 글은 닉네임이 없어 건드리지 않는다.
-- 응원·반응은 외래키 CASCADE 로 같이 지워진다.
--
-- 1) 사진 파일 — DB 가 못 지우므로 탈퇴와 같은 길(아웃박스 PURGE_MEMBER_DATA)에 맡긴다. 글을 지우면 이름을 잃으니 먼저 적재한다.
--    남아 있는 글이 같은 사진을 가리키면 지우지 않는다. 이름 형식은 FeedPhotoStorage.NAME 과 같다.
-- migration-check: ok outbox_events 를 훑지 않는다. 2026-11-19 전에 탈퇴한 회원의 공유 사진 수만큼만 넣는다(Claude 판단, 2026-12-25)
INSERT INTO outbox_events (aggregate_type, aggregate_id, event_type, payload)
SELECT DISTINCT 'MEMBER', p.member_id, 'PURGE_MEMBER_DATA', JSON_OBJECT('photos', JSON_ARRAY(p.photo))
  FROM (SELECT CASE WHEN JSON_VALID(payload) AND JSON_TYPE(JSON_EXTRACT(payload, '$.memberId')) = 'INTEGER'
                    THEN CAST(JSON_EXTRACT(payload, '$.memberId') AS SIGNED) ELSE 0 END AS member_id,
               CASE WHEN JSON_VALID(payload)
                    THEN SUBSTRING_INDEX(JSON_UNQUOTE(JSON_EXTRACT(payload, '$.photoUrl')), '/', -1) END AS photo
          FROM group_events
         WHERE sender_id IS NULL
           AND event_type = 'SESSION_SHARED') p
 WHERE p.photo REGEXP '^[0-9a-f-]{36}[.](jpg|png|webp)$'
   AND NOT EXISTS (SELECT 1 FROM group_events o
                    WHERE o.sender_id IS NOT NULL AND o.payload LIKE CONCAT('%', p.photo, '%'));

-- 2) 글
DELETE FROM group_events
 WHERE sender_id IS NULL
   AND event_type IN ('SESSION_COMPLETED', 'SESSION_SHARED');
