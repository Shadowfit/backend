-- 이미 탈퇴한 회원의 모임 가입 알림(MEMBER_JOINED)을 지운다 — payload 에 닉네임이 남아 있다(사용자 결정 2026-12-25).
--
-- 가입 알림은 시스템 글이라 sender_id 가 처음부터 NULL 이고, 그래서 탈퇴 때 «작성한 글 삭제» 에 안 걸렸다.
-- 앞으로의 탈퇴는 GroupWithdrawalService 가 지운다. 이 파일은 그 전에 탈퇴한 회원의 것만 한 번 정리한다.
--
-- payload 는 TEXT 다. JSON 이 아니거나 memberId 가 정수가 아닌 행은 누구 것인지 알 수 없으니 남긴다.
-- CASE 로 감싼 이유: AND 는 계산 순서를 보장하지 않아, 깨진 행 하나가 오류를 내면 배포가 멈춘다.
DELETE FROM group_events
 WHERE event_type = 'MEMBER_JOINED'
   AND sender_id IS NULL
   AND CASE
         WHEN NOT JSON_VALID(payload) THEN FALSE
         WHEN JSON_TYPE(JSON_EXTRACT(payload, '$.memberId')) = 'INTEGER'
           THEN NOT EXISTS (SELECT 1 FROM users u
                             WHERE u.id = CAST(JSON_EXTRACT(payload, '$.memberId') AS SIGNED))
         ELSE FALSE
       END;
