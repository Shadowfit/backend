-- 한 세션이 휴대폰 → AI → 백엔드 → DB 를 지나며 어디서 빠졌는지 맞춰 본 결과 (#1454, docs/decisions/session-delivery-counts.md).
-- app_* 는 앱이 종료 요청에, ai_* 는 AI 가 완료 통보에 실은 숫자다. NULL = 모름(옛 앱·옛 AI·재부착한 세션) — 0 으로 채우지 않는다.
-- 세션이 완료될 때 한 번 비교한다. 완료된 세션에 늦게 온 좌표는 저장하지 않으므로 그때의 DB 가 마지막 값이다.
CREATE TABLE session_delivery (
    session_id           BIGINT       NOT NULL,
    app_frames_made      INT          NULL COMMENT '앱이 보내려고 만든 프레임',
    app_frames_discarded INT          NULL COMMENT '그중 앱이 일부러 버린 것(일시정지·종료 때 남은 것, AI 배정 전)',
    app_frames_uncertain INT          NULL COMMENT '멈추거나 끝낼 때 보내던 중이라 닿았는지 모르는 것',
    ai_frames_received   INT          NULL COMMENT 'AI 가 받은 프레임(다시 보낸 것은 한 번)',
    ai_frames_judged     INT          NULL COMMENT '그중 판정에 쓴 것',
    reps_counted         INT          NULL COMMENT 'AI 가 센 총 횟수',
    reps_saved           INT          NULL COMMENT '완료 순간 DB 에 있던 회차 수',
    frames_lost          INT          NULL COMMENT '휴대폰→AI 에서 잃은 프레임. NULL = 모름',
    reps_lost_to_backend INT          NULL COMMENT 'AI→백엔드에서 잃은 회차. NULL = 모름',
    reps_lost_to_db      INT          NULL COMMENT '백엔드→DB 에서 잃은 회차. NULL = 모름',
    lost_reps            VARCHAR(255) NULL COMMENT '빠진 회차와 구간. 예: 3:AI_TO_BACKEND,7:BACKEND_TO_DB',
    result               VARCHAR(10)  NULL COMMENT 'OK / LOST / UNKNOWN. NULL = 아직 비교 전',
    compared_at          DATETIME(6)  NULL,
    PRIMARY KEY (session_id),
    KEY idx_session_delivery_compared (compared_at),
    CONSTRAINT fk_session_delivery_session FOREIGN KEY (session_id) REFERENCES exercise_sessions(id) ON DELETE CASCADE
) COMMENT = '세션의 단계별 전달 수와 빠진 구간';
