-- 세션의 프레임 입력 방식과 관절 모델 (2026-12-10, 온디바이스 설계 docs/decisions/on-device-landmarks-input-design.md §6).
-- 완료 통보(SessionCompleteRequest.analysis_source · pose_model)에서 받는다. 리포트·정확도 비교·운영 지표(어느 쪽이 몇 %)가
-- 이 값으로 갈린다.
--
--   analysis_source  SERVER  사진 입력 — 서버가 관절을 찾았다(POST /pose)
--                    DEVICE  좌표 입력 — 폰이 관절을 찾았다(POST /pose/frames)
--                    NULL    모름 — 이 컬럼이 생기기 전 세션, 구버전 AI, 프레임이 하나도 안 온 세션, AI 완료 없이 끝난 세션(#799)
--   pose_model       좌표 입력일 때 앱이 알린 관절 모델(예: blazepose_full). 그 밖은 NULL
--
-- VARCHAR 다(ENUM 아님) — 값이 늘 때 ALTER 없이 받는다(measurement_status 와 같은 방침, V37). 허용 값 검증은 Spring 이 한다
-- (model.exercise.AnalysisSource · Session.recordAnalysisSource). 기존 행은 건드리지 않는다.
ALTER TABLE exercise_sessions
    ADD COLUMN analysis_source VARCHAR(10) NULL,
    ADD COLUMN pose_model VARCHAR(30) NULL;
