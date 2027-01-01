package com.shadowfit.service.socket;

import com.shadowfit.model.group.GroupMemberStatus;
import com.shadowfit.repository.group.GroupMemberRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 열려 있는 그룹 WebSocket 연결이 <b>지금도</b> 받아도 되는지 DB 로 확인한다.
 * 조건은 핸드셰이크({@code JwtHandshakeInterceptor})와 같다: ACTIVE 멤버, 정지 아님,
 * 토큰 발급 뒤에 비밀번호를 바꾸지 않음.
 */
@Component
@RequiredArgsConstructor
public class GroupSocketAccess {

    public record Connection(Long groupId, Long memberId, Instant tokenIssuedAt) {
    }

    private final GroupMemberRepository groupMemberRepository;
    private final Clock clock;

    /** {@code connections} 중 지금도 받아도 되는 것. 조회는 한 번이다. */
    public Set<Connection> allowed(Set<Connection> connections) {
        var rows = groupMemberRepository.findSocketAccess(
                        connections.stream().map(Connection::groupId).collect(Collectors.toSet()),
                        connections.stream().map(Connection::memberId).collect(Collectors.toSet()),
                        GroupMemberStatus.ACTIVE)
                .stream()
                .collect(Collectors.toMap(r -> r.getGroupId() + ":" + r.getMemberId(), r -> r));
        LocalDateTime now = LocalDateTime.now(clock);
        return connections.stream().filter(c -> {
            var row = rows.get(c.groupId() + ":" + c.memberId());
            if (row == null) {
                return false;
            }
            if (row.getSuspendedUntil() != null && row.getSuspendedUntil().isAfter(now)) {
                return false;
            }
            return row.getCredentialsChangedAt() == null || c.tokenIssuedAt() == null
                    || !c.tokenIssuedAt().isBefore(row.getCredentialsChangedAt().atZone(clock.getZone()).toInstant());
        }).collect(Collectors.toSet());
    }
}
