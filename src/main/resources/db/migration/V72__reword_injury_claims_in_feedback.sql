-- 허리 숙임 멘트 두 개가 부상을 막아 준다거나 위험하다고 말한다. 근거가 없고 문구 기준(docs/27-ui-copy.md 5절)에 어긋난다.
-- 처음 넣은 문장(V2) 그대로일 때만 바꾼다 — 관리자 화면에서 고친 문장은 건드리지 않는다.
UPDATE exercise_feedback_templates SET message = '허리를 펴고 가슴을 들어주세요'
WHERE exercise_id = 1 AND feedback_type = 'BACK_BENT' AND persona = 'DIET'
  AND message = '허리 자세 유지하면 부상 없이 운동을 지속할 수 있어요';

UPDATE exercise_feedback_templates SET message = '허리가 굽었습니다. 가슴을 들고 천천히 허리를 펴주세요'
WHERE exercise_id = 1 AND feedback_type = 'BACK_BENT' AND persona = 'REHAB'
  AND message = '허리가 굽으면 부상 위험이 있습니다. 즉시 자세 교정해주세요';
