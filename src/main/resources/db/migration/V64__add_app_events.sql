-- 운동 화면을 연 사람이 첫 회차 전에 어디서 멈추는지 세는 최소한의 기록 (#1452, docs/decisions/app-usage-events.md).
-- 선택 동의(member_consents.consent_type = USAGE_ANALYTICS)한 회원의 것만 저장한다. 동의를 거두거나 탈퇴하면 바로, 그 밖에는 90일 뒤 지운다.
CREATE TABLE app_events (
    id          BIGINT      NOT NULL AUTO_INCREMENT,
    member_id   BIGINT      NOT NULL,
    event_id    CHAR(36)    NOT NULL COMMENT '앱이 만든 무작위 번호. 다시 보낸 것을 한 번만 저장하는 데 쓴다',
    attempt_id  CHAR(36)    NOT NULL COMMENT '운동 화면을 열 때마다 새로 만드는 무작위 번호',
    name        VARCHAR(40) NOT NULL COMMENT 'api/app-events.json 에 있는 이름만',
    choice      VARCHAR(20) NULL COMMENT '정해진 낱말만. 예: denied',
    detail      VARCHAR(20) NULL COMMENT '위치 확인의 마지막 안내. 예: OUT_OF_FRAME',
    ref_id      BIGINT      NULL COMMENT '종목 번호나 세션 번호',
    occurred_at DATETIME    NOT NULL COMMENT '휴대폰 시각. 받은 시각보다 5분 넘게 앞서면 받은 시각',
    received_at DATETIME    NOT NULL,
    app_version VARCHAR(20) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_app_events_member_event (member_id, event_id),
    KEY ix_app_events_occurred (occurred_at),
    CONSTRAINT fk_app_events_member FOREIGN KEY (member_id) REFERENCES users (id) ON DELETE CASCADE
);

-- 단계별 하루 개수. 회원 번호가 없어 원본을 지운 뒤에도 남긴다.
CREATE TABLE app_funnel_daily (
    id        BIGINT      NOT NULL AUTO_INCREMENT,
    counted_on DATE       NOT NULL,
    stage     VARCHAR(30) NOT NULL,
    attempts  INT         NOT NULL COMMENT '그날 운동 화면을 연 것 중 이 단계까지 간 수',
    PRIMARY KEY (id),
    UNIQUE KEY uk_app_funnel_daily (counted_on, stage)
);
