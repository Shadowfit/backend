package com.shadowfit.integration;

import com.shadowfit.model.outbox.OutboxEvent;
import com.shadowfit.model.outbox.OutboxEventType;
import com.shadowfit.model.outbox.DispatchOutcome;
import com.shadowfit.service.admin.AdminOutboxService;
import com.shadowfit.service.dispatch.OutboxPublisher;
import com.shadowfit.service.exercise.AnalysisStopService;
import com.shadowfit.service.exercise.SessionReattachService;
import com.shadowfit.service.group.SessionCompletedFeedService;
import com.shadowfit.service.member.MemberPurgeOutboxPublisher;
import com.shadowfit.service.member.MemberPurgeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 롤백·겹쳐 교체 중에는 새 버전이 쓴 아웃박스 행을 옛 버전이 만난다(#1409). 지금 코드를 «옛 버전» 으로 놓고,
 * 모르는 종류의 행을 직접 넣어 본다. {@code @Transactional} 을 안 쓰는 이유는 발행기가 자기 트랜잭션을 열기 때문이다.
 */
@SpringBootTest
@TestPropertySource(properties = {"scheduling.enabled=false", "spring.grpc.server.enabled=false"})
@DisplayName("모르는 아웃박스 이벤트가 섞여 있어도 나머지는 처리된다")
class OutboxRollbackCompatibilityTest {

    private static final String UNKNOWN = "TYPE_FROM_NEWER_VERSION";

    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private OutboxPublisher publisher;
    @Autowired private MemberPurgeOutboxPublisher purgePublisher;
    @Autowired private AdminOutboxService adminOutboxService;
    @Autowired private MemberPurgeService memberPurgeService;
    @MockitoBean private AnalysisStopService analysisStopService;
    @MockitoBean private SessionReattachService sessionReattachService;
    @MockitoBean private SessionCompletedFeedService sessionCompletedFeedService;

    @BeforeEach
    void setUp() {
        // 시험 DB 는 Hibernate 가 만들어 enum 값을 제한한다. 운영(Flyway)은 VARCHAR 라 같은 모양으로 바꾼다.
        jdbcTemplate.execute("DELETE FROM outbox_events");
        jdbcTemplate.execute("ALTER TABLE outbox_events ALTER COLUMN event_type VARCHAR(50) NOT NULL");
        jdbcTemplate.queryForList("SELECT constraint_name FROM information_schema.table_constraints "
                        + "WHERE UPPER(table_name) = 'OUTBOX_EVENTS' AND constraint_type = 'CHECK'", String.class)
                .forEach(name -> jdbcTemplate.execute("ALTER TABLE outbox_events DROP CONSTRAINT \"" + name + "\""));
    }

    @AfterEach
    void tearDown() {
        jdbcTemplate.execute("DELETE FROM outbox_events");
    }

    @Test
    @DisplayName("PENDING 인 모르는 종류는 집지 않고 남겨 두며, 뒤의 이벤트는 나간다")
    void unknownPending_isLeftAlone_andLaterEventsStillGo() {
        insert(UNKNOWN, "PENDING", "{}");
        insert("STOP_ANALYSIS", "PENDING", "{\"sessionId\":1}");
        insert("PURGE_MEMBER_DATA", "PENDING", "{\"photos\":[\"없는-파일.jpg\"]}");
        when(analysisStopService.stop(eq(1L), anyBoolean())).thenReturn(DispatchOutcome.SENT);

        publisher.dispatchPending();
        purgePublisher.dispatchPending();

        assertThat(status(UNKNOWN)).isEqualTo("PENDING");
        assertThat(status("STOP_ANALYSIS")).isEqualTo("SENT");
        assertThat(status("PURGE_MEMBER_DATA")).isEqualTo("SENT");
    }

    @Test
    @DisplayName("FAILED 인 모르는 종류가 있어도 관리자 실패 목록이 열린다")
    void unknownFailed_doesNotBreakAdminList() {
        insert(UNKNOWN, "FAILED", "{}");
        insert("STOP_ANALYSIS", "FAILED", "{\"sessionId\":1}");

        var page = adminOutboxService.listFailed(null, 0, 20);

        assertThat(page.content()).extracting("eventType").containsExactly("STOP_ANALYSIS");
        assertThat(page.totalElements()).isEqualTo(1);
    }

    @Test
    @DisplayName("삭제 이벤트에 모르는 항목만 있으면 보낸 것으로 치지 않는다")
    void purgeWithOnlyUnknownField_isNotTreatedAsDone() {
        assertThatThrownBy(() -> memberPurgeService.dispatch(OutboxEvent.purgeMemberData(1L, "{\"videos\":[\"a\"]}", null)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("아는 항목에 모르는 항목이 섞여 있으면 보낸 것으로 치지 않는다")
    void purgeWithMixedFields_isNotTreatedAsDone() {
        insert("PURGE_MEMBER_DATA", "PENDING", "{\"photos\":[\"없는-파일.jpg\"],\"videos\":[\"a\"]}");

        purgePublisher.dispatchPending();

        assertThat(status("PURGE_MEMBER_DATA")).isEqualTo("PENDING");
        assertThat(jdbcTemplate.queryForObject("SELECT retry_count FROM outbox_events", Integer.class)).isEqualTo(1);
    }

    @Test
    @DisplayName("삭제 이벤트에서 아는 항목이 빠져 있으면 보낸 것으로 치지 않는다")
    void purgeWithoutKnownField_isNotTreatedAsDone() {
        insert("PURGE_MEMBER_DATA", "PENDING", "{}");

        purgePublisher.dispatchPending();

        assertThat(status("PURGE_MEMBER_DATA")).isEqualTo("PENDING");
        assertThat(jdbcTemplate.queryForObject("SELECT retry_count FROM outbox_events", Integer.class)).isEqualTo(1);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"{}", "{\"sessionId\":1,\"fromNewerVersion\":\"x\"}"})
    @DisplayName("세션 이벤트는 본문에서 항목이 빠지거나 늘어도 aggregate_id 로 나간다")
    void sessionEvents_doNotDependOnPayload(String payload) {
        when(analysisStopService.stop(eq(1L), anyBoolean())).thenReturn(DispatchOutcome.SENT);
        when(sessionReattachService.reattachFromOutbox(1L)).thenReturn(DispatchOutcome.SENT);
        when(sessionCompletedFeedService.dispatch(1L)).thenReturn(DispatchOutcome.SENT);
        String[] types = {"STOP_ANALYSIS", "REATTACH_ANALYSIS", "SESSION_COMPLETED"};
        for (String type : types) {
            insert(type, "PENDING", payload);
        }

        publisher.dispatchPending();

        for (String type : types) {
            assertThat(status(type)).as(type).isEqualTo("SENT");
        }
        verify(analysisStopService).stop(eq(1L), anyBoolean());
        verify(sessionReattachService).reattachFromOutbox(1L);
        verify(sessionCompletedFeedService).dispatch(1L);
    }

    @Test
    @DisplayName("종류마다 적어 둔 옛 본문이 지금 만드는 본문과 같다")
    void everyType_hasStoredExample() throws IOException {
        for (OutboxEventType type : OutboxEventType.values()) {
            Function<OutboxEventType, OutboxEvent> create = t -> switch (t) {
                case STOP_ANALYSIS -> OutboxEvent.stopAnalysis(1L, null);
                case REATTACH_ANALYSIS -> OutboxEvent.reattachAnalysis(1L, null);
                case PUSH_NOTIFICATION -> OutboxEvent.pushNotification(1L, null);
                case SESSION_COMPLETED -> OutboxEvent.sessionCompleted(1L, null);
                case GENERATE_WEEKLY_REPORT -> OutboxEvent.generateWeeklyReport(1L, null);
                case UNLINK_KAKAO -> OutboxEvent.unlinkKakao(1L, "123", null);
                case PURGE_MEMBER_DATA -> OutboxEvent.purgeMemberData(1L, "{\"sessionIds\":[1,2]}", null);
            };
            assertThat(create.apply(type).getPayload()).as(type.name()).isEqualTo(example(type.name()));
        }
    }

    @Test
    @DisplayName("삭제 이벤트의 옛 본문을 지금 코드가 읽는다")
    void storedPurgeExamples_areReadable() throws IOException {
        for (String name : new String[]{"PURGE_MEMBER_DATA", "PURGE_MEMBER_DATA.photos"}) {
            memberPurgeService.dispatch(OutboxEvent.purgeMemberData(1L, example(name), null));
        }
    }

    private String example(String name) throws IOException {
        try (var in = getClass().getResourceAsStream("/outbox/" + name + ".json")) {
            assertThat(in).as("src/test/resources/outbox/%s.json 을 더한다", name).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
        }
    }

    private void insert(String type, String status, String payload) {
        jdbcTemplate.update("INSERT INTO outbox_events (aggregate_type, aggregate_id, event_type, payload, status, "
                + "retry_count, requeue_count, created_at) VALUES ('MEMBER', 1, ?, ?, ?, 0, 0, CURRENT_TIMESTAMP)",
                type, payload, status);
    }

    private String status(String type) {
        return jdbcTemplate.queryForObject("SELECT status FROM outbox_events WHERE event_type = ?", String.class, type);
    }
}
