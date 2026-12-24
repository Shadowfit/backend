-- 리포트 대표 프레임 보존 — docs/decisions/representative-frame-copy-and-raw-retention.md
-- (2026-10-02 사용자 confirm: Tier 1 미수행 · 이관 채택 · ① ㄷ 별도 표 · ② A 읽기 폴백 · ③ 가 보존 기간 그대로).
--
-- 리포트가 읽는 좌표는 세션당 «worst 회차의 대표 프레임» 한 장뿐인데, 지금까지는 session_reports 에
-- pose_data.id 만 남기고 조회 때 원본을 다시 읽었다. pose_data 파티션은 retention-buffer-months 뒤
-- 드롭되므로 그 뒤로는 리포트는 남는데 자세 그림만 사라졌다. 그 한 장을 완료 시점에 여기로 복사해
-- 원본 TTL 밖에 둔다 — exercise_session_sets(V26)가 세트 요약을 같은 이유로 따로 둔 것과 같은 자리다.
--
-- session_reports 의 컬럼으로 넣지 않는 이유 — 이 JSON(저장 크기 약 2.6KB)은 off-page 로 나가지 않고
-- 행 안에 저장된다(loadtest/results/json-offpage-check-2026-10-02). 리포트 행에 섞으면 주간 집계
-- (JSON_TABLE, WeeklySummaryQueryRepositoryImpl)가 훑는 행이 그만큼 커진다.
--
-- PK = report_id. 리포트당 대표 프레임은 하나다. 유효한 대표 프레임이 없는 세션은 행이 안 생긴다.
-- FK ON DELETE CASCADE — 세션 삭제·회원 탈퇴가 session_reports 를 지우면 같이 지워진다. 좌표는 신체
-- 정보라 리포트보다 오래 남아서는 안 된다.
CREATE TABLE session_report_poses (
    report_id         BIGINT NOT NULL,
    joint_coordinates JSON   NOT NULL COMMENT 'worst 회차 대표 프레임의 관절 좌표 — 완료 시점에 pose_data 에서 복사',
    PRIMARY KEY (report_id),
    CONSTRAINT fk_report_poses_report FOREIGN KEY (report_id) REFERENCES session_reports(id) ON DELETE CASCADE
) COMMENT = '리포트 대표 프레임 좌표 — pose_data 파티션 드롭 뒤에도 남는다';
