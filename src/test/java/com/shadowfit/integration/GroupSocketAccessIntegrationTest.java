package com.shadowfit.integration;

import com.shadowfit.model.group.Group;
import com.shadowfit.model.group.GroupMember;
import com.shadowfit.model.group.GroupMemberStatus;
import com.shadowfit.model.group.GroupRole;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.repository.group.GroupMemberRepository;
import com.shadowfit.repository.group.GroupRepository;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.service.socket.GroupSocketAccess;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@TestPropertySource(properties = "scheduling.enabled=false")
@DisplayName("그룹 WebSocket 자격 확인 — 다른 서버에서 바뀐 것도 DB 로 걸린다")
class GroupSocketAccessIntegrationTest {

    @Autowired private GroupSocketAccess access;
    @Autowired private MemberRepository memberRepository;
    @Autowired private GroupRepository groupRepository;
    @Autowired private GroupMemberRepository groupMemberRepository;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private Clock clock;

    @Test
    @DisplayName("ACTIVE 만 남고, 나간 사람·정지·발급 뒤 비밀번호 변경은 빠진다")
    void onlyCurrentlyEntitledConnectionsRemain() {
        Instant issuedAt = clock.instant().minusSeconds(60);
        Member ok = member();
        Member left = member();
        Member suspended = member();
        Member changed = member();
        Member changedBefore = member();
        Group group = groupRepository.saveAndFlush(Group.builder()
                .name("socket-access").inviteCode(UUID.randomUUID().toString().substring(0, 8)).createdBy(ok).build());
        join(group, ok, GroupMemberStatus.ACTIVE);
        join(group, left, GroupMemberStatus.LEFT);
        join(group, suspended, GroupMemberStatus.ACTIVE);
        join(group, changed, GroupMemberStatus.ACTIVE);
        join(group, changedBefore, GroupMemberStatus.ACTIVE);
        LocalDateTime now = LocalDateTime.now(clock);
        jdbc.update("UPDATE users SET suspended_until = ? WHERE id = ?", now.plusDays(1), suspended.getId());
        jdbc.update("UPDATE users SET credentials_changed_at = ? WHERE id = ?", now, changed.getId());
        jdbc.update("UPDATE users SET credentials_changed_at = ? WHERE id = ?", now.minusDays(1), changedBefore.getId());

        var connections = Set.of(
                connection(group, ok, issuedAt), connection(group, left, issuedAt),
                connection(group, suspended, issuedAt), connection(group, changed, issuedAt),
                connection(group, changedBefore, issuedAt));

        assertThat(access.allowed(connections)).extracting(GroupSocketAccess.Connection::memberId)
                .containsExactlyInAnyOrder(ok.getId(), changedBefore.getId());
    }

    private Member member() {
        String id = UUID.randomUUID().toString().substring(0, 8);
        return memberRepository.saveAndFlush(Member.builder().email(id + "@test.com").username(id)
                .password("dummy").role(UserRole.USER).build());
    }

    private void join(Group group, Member member, GroupMemberStatus status) {
        groupMemberRepository.saveAndFlush(GroupMember.builder()
                .group(group).member(member).role(GroupRole.MEMBER).status(status).build());
    }

    private static GroupSocketAccess.Connection connection(Group group, Member member, Instant issuedAt) {
        return new GroupSocketAccess.Connection(group.getId(), member.getId(), issuedAt);
    }
}
