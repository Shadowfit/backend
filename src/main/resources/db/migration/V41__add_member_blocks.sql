-- 회원 차단 (문서 40 R3, 2026-12-03 결정: 양방향으로 안 보임, 모임 멤버십은 유지).
--
-- 한 방향으로 저장하고(누가 누구를) 조회는 양방향으로 본다 — 내가 막았든 상대가 나를 막았든 서로의 글·응원·알림이 안 보인다.
-- 해제는 막은 사람만 할 수 있다(행의 blocker 가 본인일 때).
-- 어느 쪽이 탈퇴해도 행이 남을 이유가 없어 둘 다 CASCADE.
CREATE TABLE member_blocks (
    id         BIGINT   NOT NULL AUTO_INCREMENT,
    blocker_id BIGINT   NOT NULL,
    blocked_id BIGINT   NOT NULL,
    created_at DATETIME NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_member_blocks_pair (blocker_id, blocked_id),
    -- 양방향 조회의 반대쪽(«나를 막은 사람») — 선두 열이 blocked_id 인 인덱스가 따로 있어야 한다.
    KEY ix_member_blocks_blocked (blocked_id),
    CONSTRAINT fk_member_blocks_blocker FOREIGN KEY (blocker_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT fk_member_blocks_blocked FOREIGN KEY (blocked_id) REFERENCES users (id) ON DELETE CASCADE
);
