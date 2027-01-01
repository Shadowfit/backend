-- 푸시업 종목. 횟수만 세고(repetition_only), 실제 영상으로 문턱을 확인할 때까지 꺼 둔다(analysis_supported = FALSE).
-- 켜는 것은 관리자 화면에서 한다 — docs/decisions/push-up-repetition-counting.md
-- id 를 정하지 않는다: 관리자가 만든 종목이 이미 쓰고 있을 수 있어서 앱도 code 로 찾는다. 같은 code 가 있으면 건드리지 않는다.
INSERT INTO exercises (name, code, category_id, description, target_joints, expected_duration_minutes, analysis_supported, repetition_only)
SELECT '푸시업', 'PUSH_UP', c.id, '손을 어깨너비로 짚고 가슴이 바닥에 닿을 듯 내려갔다 밀어 올리는 상체 운동.',
       '["shoulder","elbow","wrist"]', 10, FALSE, TRUE
FROM categories c
WHERE c.name = 'UPPER' AND NOT EXISTS (SELECT 1 FROM exercises e WHERE e.code = 'PUSH_UP');
