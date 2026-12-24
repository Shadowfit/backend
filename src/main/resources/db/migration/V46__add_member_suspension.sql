-- 회원 기간 정지 (문서 40 R4). NULL = 정상, 미래 = 정지 중, 과거 = 만료(다시 정상), 9999-12-31 = 영구.
-- 만료는 요청 때 시각을 비교해 판정한다 — 푸는 스케줄러가 없다.
-- 인덱스는 피드·친구 현황이 «지금 정지 중인 회원» 을 찾을 때 쓴다(MemberRepository.findSuspendedIds). 대부분 NULL 이라 읽는 범위가 작다.
ALTER TABLE users ADD COLUMN suspended_until DATETIME NULL;
CREATE INDEX ix_users_suspended_until ON users (suspended_until);
