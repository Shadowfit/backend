package com.shadowfit.integration;

import com.shadowfit.dto.moderation.ReportRequestDto;
import com.shadowfit.model.group.EventCheer;
import com.shadowfit.model.group.Group;
import com.shadowfit.model.group.GroupEvent;
import com.shadowfit.model.group.GroupMember;
import com.shadowfit.model.group.GroupMemberStatus;
import com.shadowfit.model.group.GroupRole;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.model.moderation.ReportReason;
import com.shadowfit.model.moderation.ReportTargetType;
import com.shadowfit.service.moderation.AdminModerationService;
import com.shadowfit.service.moderation.ContentReportService;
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

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** 신고·숨김·삭제·복구 한 번에 나가는 쿼리 수. 모임 쪽 창구(GroupContentAccess)를 거쳐도 쿼리가 늘지 않아야 한다(#1408). */
@SpringBootTest(properties = {"scheduling.enabled=false", "spring.grpc.server.enabled=false", "moderation.auto-hide-threshold=1"})
@Transactional
@DisplayName("신고 처리 — 쿼리 수가 늘지 않았다")
class ModerationQueryCountIntegrationTest {

    @Autowired private ContentReportService reports;
    @Autowired private AdminModerationService admin;
    @Autowired private EntityManager em;

    private Statistics statistics;

    @BeforeEach
    void setUp() {
        statistics = em.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
    }

    @AfterEach
    void tearDown() {
        statistics.setStatisticsEnabled(false);
    }

    @Test
    void counts() {
        Member author = member("mq_author");
        Member reporter = member("mq_reporter");
        Group group = Group.builder().name("모임").inviteCode("MQCODE01").createdBy(author).build();
        em.persist(group);
        for (Member m : new Member[]{author, reporter}) {
            em.persist(GroupMember.builder().group(group).member(m).role(GroupRole.MEMBER).status(GroupMemberStatus.ACTIVE).build());
        }
        GroupEvent post = GroupEvent.builder().group(group).seq(1L).eventType("SESSION_COMPLETED").sender(author).payload("{}").build();
        em.persist(post);
        EventCheer cheer = EventCheer.builder().event(post).member(author).message("응원").build();
        em.persist(cheer);

        Map<String, Long> counts = new LinkedHashMap<>();
        for (ReportTargetType type : new ReportTargetType[]{ReportTargetType.FEED_POST, ReportTargetType.CHEER}) {
            Long id = type == ReportTargetType.CHEER ? cheer.getId() : post.getId();
            counts.put(type + " 신고와 자동 숨김", queries(() ->
                    reports.report(reporter.getId(), new ReportRequestDto(type, id, ReportReason.values()[0], null))));
            counts.put(type + " 복구", queries(() -> admin.restore(type, id, "admin@test.local", null)));
            counts.put(type + " 삭제", queries(() -> admin.remove(type, id, "admin@test.local", null)));
        }
        assertThat(counts).isEqualTo(Map.of( // 창구를 만들기 전(2027-01-02)과 같은 값
                "FEED_POST 신고와 자동 숨김", 6L, "FEED_POST 복구", 4L, "FEED_POST 삭제", 4L,
                "CHEER 신고와 자동 숨김", 7L, "CHEER 복구", 4L, "CHEER 삭제", 4L));
    }

    private long queries(Runnable work) {
        em.flush();
        em.clear();
        statistics.clear();
        work.run();
        em.flush();
        return statistics.getPrepareStatementCount();
    }

    private Member member(String username) {
        Member m = Member.builder().email(username + "@test.local").username(username).password("x").role(UserRole.USER).build();
        em.persist(m);
        return m;
    }
}
