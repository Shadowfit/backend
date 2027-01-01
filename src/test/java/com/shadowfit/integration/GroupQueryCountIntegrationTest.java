package com.shadowfit.integration;

import com.shadowfit.model.group.Group;
import com.shadowfit.model.group.GroupInvitation;
import com.shadowfit.model.group.GroupMember;
import com.shadowfit.model.group.GroupMemberStatus;
import com.shadowfit.model.group.GroupRole;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.service.group.GroupInvitationService;
import com.shadowfit.service.group.GroupService;
import jakarta.persistence.EntityManager;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 모임 화면 조회의 쿼리 수가 모임·멤버 수에 따라 늘지 않는가(N+1).
 *
 * <p>통계는 SessionFactory 전체의 값이라 배경 스케줄러의 쿼리도 센다. 그래서 스케줄러를 끈 컨텍스트에서 돌린다.
 */
@SpringBootTest(properties = {"scheduling.enabled=false", "spring.grpc.server.enabled=false"})
@Transactional
@DisplayName("모임 조회 — 행이 늘어도 쿼리 수는 그대로다")
class GroupQueryCountIntegrationTest {

    private static final int ROWS = 5;

    @Autowired private GroupService groupService;
    @Autowired private GroupInvitationService invitationService;
    @Autowired private EntityManager em;

    private Statistics statistics;
    private Member me;

    @BeforeEach
    void setUp() {
        statistics = em.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        me = member("qc_me");
    }

    @AfterEach
    void tearDown() {
        statistics.setStatisticsEnabled(false);
    }

    @Test
    @DisplayName("내 모임 목록 — 쿼리 1번")
    void listMyGroups() {
        for (int i = 0; i < ROWS; i++) {
            join(group(i, member("qc_owner" + i)), me);
        }
        assertThat(queriesOf(() -> {
            var groups = groupService.listMyGroups(me.getId());
            assertThat(groups).hasSize(ROWS).allSatisfy(g -> assertThat(g.getName()).startsWith("모임"));
            return groups;
        })).isEqualTo(1);
    }

    @Test
    @DisplayName("모임 상세 — 모임·권한·멤버 목록 3번")
    void groupDetail() {
        Group group = group(0, me);
        join(group, me);
        for (int i = 0; i < ROWS; i++) {
            join(group, member("qc_member" + i));
        }
        assertThat(queriesOf(() -> {
            var detail = groupService.getGroupDetail(group.getId(), me.getId());
            assertThat(detail.getMembers()).hasSize(ROWS + 1)
                    .allSatisfy(m -> assertThat(m.getUsername()).startsWith("qc_"));
            return detail;
        })).isEqualTo(3);
    }

    @Test
    @DisplayName("받은 초대 목록 — 쿼리 1번")
    void listMyInvitations() {
        for (int i = 0; i < ROWS; i++) {
            Member inviter = member("qc_inviter" + i);
            em.persist(GroupInvitation.builder().group(group(i, inviter)).inviter(inviter).invitee(me).build());
        }
        assertThat(queriesOf(() -> {
            var invitations = invitationService.listMyInvitations(me.getId());
            assertThat(invitations).hasSize(ROWS).allSatisfy(v -> assertThat(v.getGroupName()).startsWith("모임"));
            return invitations;
        })).isEqualTo(1);
    }

    private long queriesOf(Supplier<?> action) {
        em.flush();
        em.clear(); // 준비하며 만든 엔티티가 남아 있으면 지연 로딩이 쿼리 없이 끝나 N+1 이 안 보인다
        statistics.clear();
        action.get();
        return statistics.getPrepareStatementCount();
    }

    private Member member(String username) {
        Member m = Member.builder().email(username + "@test.local").username(username).password("x").role(UserRole.USER).build();
        em.persist(m);
        return m;
    }

    private Group group(int i, Member creator) {
        Group g = Group.builder().name("모임" + i).inviteCode("QCCODE0" + i).createdBy(creator).build();
        em.persist(g);
        return g;
    }

    private void join(Group group, Member member) {
        em.persist(GroupMember.builder().group(group).member(member).role(GroupRole.MEMBER).status(GroupMemberStatus.ACTIVE).build());
    }
}
