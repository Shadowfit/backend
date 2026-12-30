-- 늘 비어 있던 리포트 열 둘을 지운다(#1446, 2026-12-30 사용자 결정, docs/tasks/54-unused-schema-2026-12-30.md).
-- 코드에서는 앞 배포(#1605)에서 먼저 뺐다. 이 뒤로는 그 배포보다 앞선 버전으로 되돌릴 수 없다.
-- 응답의 comparisonWithPrevious 는 조회할 때 계산하는 값이라 그대로다.
-- 머지 전에 운영에서 두 열의 값이 0건인지 확인한다(위 문서 «머지 전»).
-- migration-check: ok 앞 배포에서 코드가 이미 쓰지 않게 한 열
ALTER TABLE session_reports DROP COLUMN summary, DROP COLUMN comparison_with_previous;
