-- 운동 수준을 마지막으로 바꾼 시각. 다음 운동 추천은 직전 세션의 난이도에서 오르내리는데, 수준을 직접 바꾸면
-- 그 뒤의 세션만 보고 새 수준에서 다시 시작한다. NULL = 이 컬럼이 생긴 뒤로 바꾼 적 없음(모든 세션을 본다).
ALTER TABLE users ADD COLUMN workout_level_changed_at DATETIME NULL;
