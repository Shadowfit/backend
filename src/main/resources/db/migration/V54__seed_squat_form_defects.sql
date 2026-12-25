-- 스쿼트 자세 결함 두 가지(TRUNK_FOLD 상체만 접힘 · HEEL_LIFT 뒤꿈치 들림)의 멘트.
-- 이 행이 없으면 FeedbackLogService 가 AI 가 보낸 유형을 거절한다 — AI 서버보다 먼저 배포한다.
-- 문구는 Claude 선택(사용자 미확정). 관리자 화면에서 고칠 수 있는 값이라 이미 있으면 건드리지 않는다.
INSERT IGNORE INTO exercise_feedback_templates (exercise_id, feedback_type, persona, message, priority) VALUES
(1, 'TRUNK_FOLD', 'BEGINNER', '상체가 많이 숙여졌어요. 가슴을 들고 무릎을 굽혀 앉아보세요', 3),
(1, 'TRUNK_FOLD', 'ADVANCED', '상체 과다 전경. 가슴을 세우고 무릎과 고관절을 함께 굽힐 것', 3),
(1, 'TRUNK_FOLD', 'DIET',     '상체를 세우고 앉으면 하체를 더 많이 쓸 수 있어요', 3),
(1, 'TRUNK_FOLD', 'REHAB',    '상체가 많이 숙여졌습니다. 가슴을 들고 천천히 앉아주세요', 3),
(1, 'HEEL_LIFT',  'BEGINNER', '뒤꿈치가 들렸어요. 발바닥 전체로 바닥을 눌러보세요', 15),
(1, 'HEEL_LIFT',  'ADVANCED', '뒤꿈치 들림. 무게중심을 발 중앙에 둘 것', 15),
(1, 'HEEL_LIFT',  'DIET',     '발바닥 전체로 밀면 하체에 힘이 더 잘 들어가요', 15),
(1, 'HEEL_LIFT',  'REHAB',    '뒤꿈치가 들렸습니다. 뒤꿈치가 닿는 깊이까지만 앉아주세요', 15);
