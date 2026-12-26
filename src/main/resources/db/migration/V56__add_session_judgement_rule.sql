-- 세션의 횟수·자세를 판정한 규칙 (2026-12-26, docs/decisions/judgement-rule-version.md).
-- 완료 통보(SessionCompleteRequest.judgement_rule)에서 받는다. «코드 버전-정석 기준-주의 기준», 예: r1-80-60.
-- 세션 표는 계속 커지므로 즉시 끝나는 방식만 허용한다. 안 되면 MySQL 이 바로 거절한다(large-table-ddl-in-deploy.md).
-- NULL = 모름: 이 컬럼이 생기기 전 세션, 구버전 AI, AI 완료 없이 끝난 세션(#799). 뒤늦게 채우지 않는다 — 그때의 규칙을 알 수 없다.
ALTER TABLE exercise_sessions
    ADD COLUMN judgement_rule VARCHAR(40) NULL,
    ALGORITHM=INSTANT;
