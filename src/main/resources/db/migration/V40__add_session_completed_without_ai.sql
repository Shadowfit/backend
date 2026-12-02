-- AI 완료 콜백 없이 Spring 이 pose_data 만으로 완료시킨 세션 표시 (이슈 #799, 2026-12-02 결정: (b) Spring 쪽 리컨실리에이션).
--
-- AI→Spring CompleteAnalysis 는 아웃박스가 아니라 AI 인메모리 재시도(3회, 약 19초)뿐이라, 배포·재기동 창에 결과가 사라질 수 있다.
-- 그때 타임아웃 스케줄러가 FAILED 로 걷던 세션 중 pose_data(인정 반복·미인정 시도)가 있는 것은 COMPLETED 로 닫는다.
-- 싱크 통계·세트·리포트는 원래부터 Spring 이 pose_data 로 계산하므로 같은 값이 나온다. 다른 점은 둘:
--   · 횟수가 AI 의 total_reps 가 아니라 pose_data 의 rep 수다(프레임 배치가 유실된 rep 은 빠질 수 있다)
--   · 측정 사유(measurement_status)가 없다 — pose_data 가 있는 세션만 이 경로를 타므로 «측정됨» 이다
-- 앱은 이 값으로 «AI 요약 없이 완료» 를 표시한다.
--
-- ⚠️ V38(shedlock, PR #967)·V39(outbox 감사, PR #968)가 먼저 적용돼야 한다 — Flyway outOfOrder 꺼짐.
-- MySQL 8 은 끝에 붙이는 ADD COLUMN 을 INSTANT 로 처리한다. 기존 행은 FALSE(= AI 가 완료시켰거나 완료 전)다.
ALTER TABLE exercise_sessions
    ADD COLUMN completed_without_ai BOOLEAN NOT NULL DEFAULT FALSE;
