package com.shadowfit.integration;

import com.shadowfit.dto.moderation.AdminReportTargetDto;
import com.shadowfit.model.group.EventCheer;
import com.shadowfit.model.group.Group;
import com.shadowfit.model.group.GroupEvent;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.model.moderation.ContentReport;
import com.shadowfit.model.moderation.ReportReason;
import com.shadowfit.model.moderation.ReportStatus;
import com.shadowfit.model.moderation.ReportTargetType;
import com.shadowfit.service.moderation.AdminModerationService;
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

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 관리자 신고 목록의 쿼리 수가 신고 대상 수에 따라 늘지 않는가(N+1, 이슈 1365). */
@SpringBootTest(properties = {"scheduling.enabled=false", "spring.grpc.server.enabled=false"})
@Transactional
@DisplayName("관리자 신고 목록 — 대상이 늘어도 쿼리 수는 그대로다")
class AdminReportQueryCountIntegrationTest {

    @Autowired private AdminModerationService service;
    @Autowired private EntityManager em;

    private Statistics statistics;
    private Member reporter;

    @BeforeEach
    void setUp() {
        statistics = em.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        reporter = member("rq_reporter");
    }

    @AfterEach
    void tearDown() {
        statistics.setStatisticsEnabled(false);
    }

    @Test
    @DisplayName("글·응원·회원이 섞인 목록 — 종류마다 1건일 때와 6건일 때 쿼리 수가 같다")
    void sameQueryCountRegardlessOfRows() {
        reportOneOfEach(0);
        long one = queriesFor(3);
        for (int i = 1; i <= 5; i++) {
            reportOneOfEach(i);
        }
        long six = queriesFor(18);
        assertThat(six).as("1건씩 %d번 → 6건씩 %d번", one, six).isEqualTo(one);
    }

    @Test
    @DisplayName("대상이 이미 지워진 신고도 목록에 남고 내용만 비어 있다")
    void missingTargets() {
        Member owner = member("rq_owner");
        report(ReportTargetType.FEED_POST, 9_000_001L, owner);
        report(ReportTargetType.CHEER, 9_000_002L, owner);
        em.flush();
        em.clear();

        assertThat(targets()).hasSize(2).allSatisfy(d -> {
            assertThat(d.targetExists()).isFalse();
            assertThat(d.ownerUsername()).isEqualTo("rq_owner");
            assertThat(d.groupName()).isNull();
        });
    }

    private long queriesFor(int expectedRows) {
        em.flush();
        em.clear(); // 준비하며 만든 엔티티가 남아 있으면 조회가 쿼리 없이 끝나 N+1 이 안 보인다
        statistics.clear();
        List<AdminReportTargetDto> items = targets();
        long count = statistics.getPrepareStatementCount();

        // 쿼리만 줄고 내용이 뒤바뀌면 안 된다 — 이름 끝의 번호가 같은 것끼리 묶였는지 본다
        assertThat(items).hasSize(expectedRows).allSatisfy(d -> {
            assertThat(d.targetExists()).isTrue();
            String n = d.ownerUsername().substring(d.ownerUsername().lastIndexOf('_') + 1);
            switch (d.targetType()) {
                case FEED_POST -> {
                    assertThat(d.ownerUsername()).startsWith("rq_author_");
                    assertThat(d.groupName()).isEqualTo("모임" + n);
                    assertThat(d.text()).isEqualTo("글" + n);
                }
                case CHEER -> {
                    assertThat(d.ownerUsername()).startsWith("rq_cheerer_");
                    assertThat(d.groupName()).isEqualTo("모임" + n);
                    assertThat(d.text()).isEqualTo("응원" + n);
                }
                case MEMBER -> assertThat(d.text()).isEqualTo("rq_bad_" + n);
            }
        });
        return count;
    }

    private List<AdminReportTargetDto> targets() {
        return service.targets(ReportStatus.OPEN, null, 0, 100).content();
    }

    private void reportOneOfEach(int i) {
        Member author = member("rq_author_" + i);
        Member cheerer = member("rq_cheerer_" + i);
        Member bad = member("rq_bad_" + i);
        Group group = Group.builder().name("모임" + i).inviteCode("RQCODE0" + i).createdBy(author).build();
        em.persist(group);
        GroupEvent post = GroupEvent.builder().group(group).seq(1L).eventType("SESSION_COMPLETED").sender(author)
                .payload("{\"caption\":\"글" + i + "\"}").build();
        em.persist(post);
        EventCheer cheer = EventCheer.builder().event(post).member(cheerer).message("응원" + i).build();
        em.persist(cheer);
        report(ReportTargetType.FEED_POST, post.getId(), author);
        report(ReportTargetType.CHEER, cheer.getId(), cheerer);
        report(ReportTargetType.MEMBER, bad.getId(), bad);
    }

    private void report(ReportTargetType type, Long targetId, Member owner) {
        em.persist(ContentReport.builder().reporter(reporter).targetType(type).targetId(targetId).targetOwner(owner)
                .reason(ReportReason.values()[0]).build());
    }

    private Member member(String username) {
        Member m = Member.builder().email(username + "@test.local").username(username).password("x").role(UserRole.USER).build();
        em.persist(m);
        return m;
    }
}
