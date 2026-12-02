-- 실패한 아웃박스를 사람이 보고 다시 보낼 수 있게 (문서 38 D2, 2026-12-02 결정: 관리자 화면 + 재전송).
--
-- last_error       : 마지막 실패 원인(예외 종류·메시지 앞부분). 재시도·종료 실패 때 발행기가 적는다.
--                    전에는 FAILED 가 «왜» 실패했는지 행에 남지 않아 로그를 뒤져야 했다.
-- requeue_count    : 관리자가 다시 보낸 횟수
-- last_requeued_at : 마지막으로 다시 보낸 시각
-- last_requeued_by : 다시 보낸 관리자(이메일). 감사 기록 — 누가 무엇을 되살렸는지
--
-- ⚠️ V38(shedlock, PR #967)이 먼저 적용돼야 한다 — Flyway 는 순서가 뒤바뀐 버전을 거절한다(outOfOrder 꺼짐).
-- MySQL 8 은 끝에 붙이는 ADD COLUMN 을 INSTANT 로 처리하므로 테이블 재작성이 없다.
ALTER TABLE outbox_events
    ADD COLUMN last_error       VARCHAR(500) NULL,
    ADD COLUMN requeue_count    INT          NOT NULL DEFAULT 0,
    ADD COLUMN last_requeued_at DATETIME     NULL,
    ADD COLUMN last_requeued_by VARCHAR(100) NULL;
