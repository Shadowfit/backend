package com.shadowfit.integration;

import com.shadowfit.dto.exercises.VideoRequestDto;
import com.shadowfit.dto.group.CreateGroupRequestDto;
import com.shadowfit.dto.group.CreateInvitationRequestDto;
import com.shadowfit.dto.group.JoinGroupRequestDto;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.model.exercise.Category;
import com.shadowfit.model.exercise.Exercise;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.SelectedPersona;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.repository.exercise.CategoryRepository;
import com.shadowfit.repository.exercise.ExercisesRepository;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.service.exercise.SessionService;
import com.shadowfit.service.group.GroupInvitationService;
import com.shadowfit.service.group.GroupService;
import com.shadowfit.service.member.MemberService;
import com.shadowfit.support.MySqlContainerSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 잠금을 기다린 뒤의 확인이 «기다리는 동안 커밋된 것» 을 보는가 — 실 MySQL(REPEATABLE READ).
 *
 * <p>트랜잭션의 첫 «잠그지 않는 읽기» 가 스냅숏을 고정한다. 그 뒤 잠금을 기다렸다 얻어도, 이어지는 잠그지 않는 읽기는 옛 스냅숏을
 * 본다({@code SessionStartSnapshotRaceTest} 와 같은 유형). 앞 트랜잭션이 커밋하지 않은 동안 뒤 트랜잭션이 그 표의 잠금을
 * 기다리는 것을 확인한 다음에 커밋하므로 타이밍에 기대지 않는다.
 */
@SpringBootTest(properties = {"scheduling.enabled=false", "spring.grpc.server.enabled=false"})
@ActiveProfiles("race")
@DisplayName("잠금을 기다린 뒤에도 최신 상태를 보고 판단하는가")
class StaleReadAfterLockRaceTest extends MySqlContainerSupport {

    private static final String CATEGORY = "STALE_READ";

    @Autowired private MemberService memberService;
    @Autowired private GroupService groupService;
    @Autowired private GroupInvitationService invitationService;
    @Autowired private SessionService sessionService;
    @Autowired private MemberRepository memberRepository;
    @Autowired private ExercisesRepository exercisesRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private JdbcTemplate jdbc;

    private Member alice;
    private Member bob;

    @BeforeEach
    void setUp() {
        tearDown();
        alice = member("stalealice");
        bob = member("stalebob");
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE o FROM outbox_events o JOIN users u ON u.id = o.aggregate_id "
                + "WHERE u.username LIKE 'stale%' AND o.event_type = 'PURGE_MEMBER_DATA'");
        jdbc.update("DELETE g FROM workout_groups g JOIN users u ON u.id = g.created_by WHERE u.username LIKE 'stale%'");
        jdbc.update("DELETE s FROM exercise_sessions s JOIN users u ON u.id = s.member_id WHERE u.username LIKE 'stale%'");
        jdbc.update("DELETE FROM users WHERE username LIKE 'stale%'");
        jdbc.update("DELETE e FROM exercises e JOIN categories c ON c.id = e.category_id WHERE c.name = ?", CATEGORY);
        jdbc.update("DELETE FROM categories WHERE name = ?", CATEGORY);
    }

    @Test
    @DisplayName("혼자 남은 그룹장이 탈퇴하는 순간 누가 가입하면 모임을 지우지 않고 탈퇴를 거절한다")
    void withdrawalSeesMemberWhoJustJoined() throws Exception {
        Long groupId = groupService.createGroup(alice.getId(), new CreateGroupRequestDto("모임")).getId();
        String code = jdbc.queryForObject("SELECT invite_code FROM workout_groups WHERE id = ?", String.class, groupId);

        Throwable result = overlap("workout_groups",
                () -> groupService.joinByInviteCode(bob.getId(), new JoinGroupRequestDto(code)),
                () -> memberService.deleteAccount(alice.getEmail()));

        assertThat(jdbc.queryForList("SELECT member_id FROM group_members WHERE group_id = ? AND status = 'ACTIVE'",
                Long.class, groupId))
                .as("방금 가입한 사람의 모임이 남아 있어야 한다 (탈퇴 결과: %s)", result)
                .containsExactlyInAnyOrder(alice.getId(), bob.getId());
        assertError(result, ErrorCode.OWNER_MUST_TRANSFER_FIRST);
    }

    @Test
    @DisplayName("초대 수락을 두 번 눌러도 두 번째는 500 이 아니라 409 다")
    void secondAcceptIsConflict() throws Exception {
        Long groupId = groupService.createGroup(alice.getId(), new CreateGroupRequestDto("모임")).getId();
        Long invitationId = invitationService.invite(groupId, alice.getId(),
                new CreateInvitationRequestDto(bob.getId())).getId();

        Throwable result = overlap("workout_groups",
                () -> invitationService.accept(invitationId, bob.getId()),
                () -> invitationService.accept(invitationId, bob.getId()));

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM group_members WHERE group_id = ? AND member_id = ?",
                Integer.class, groupId, bob.getId())).isEqualTo(1);
        assertThat(result).as("두 번째 수락의 결과").isInstanceOf(BusinessException.class);
        assertThat(((BusinessException) result).getErrorCode())
                .isIn(ErrorCode.ALREADY_GROUP_MEMBER, ErrorCode.INVITATION_ALREADY_RESPONDED);
    }

    @Test
    @DisplayName("비교용 — 세션이 먼저 커밋됐으면 탈퇴의 삭제 목록에 들어간다")
    void purgeListContainsEarlierSession() {
        VideoRequestDto dto = VideoRequestDto.builder().exerciseId(exercise()).build();
        Long sessionId = sessionService.createSession(dto, alice.getId(), "").getId();

        memberService.deleteAccount(alice.getEmail());

        assertPurged(sessionId);
    }

    @Test
    @DisplayName("탈퇴하는 순간 시작된 세션도 삭제 목록에 들어간다")
    void purgeListContainsSessionStartedMeanwhile() throws Exception {
        VideoRequestDto dto = VideoRequestDto.builder().exerciseId(exercise()).build();
        Long[] sessionId = new Long[1];

        Throwable result = overlap("users",
                () -> sessionId[0] = sessionService.createSession(dto, alice.getId(), "").getId(),
                () -> memberService.deleteAccount(alice.getEmail()));

        assertThat(result).as("첫 좌표가 오기 전의 세션은 탈퇴를 막지 않는다").isNull();
        assertPurged(sessionId[0]);
    }

    private void assertPurged(Long sessionId) {
        List<String> payloads = jdbc.queryForList(
                "SELECT payload FROM outbox_events WHERE aggregate_id = ? AND event_type = 'PURGE_MEMBER_DATA'",
                String.class, alice.getId());
        assertThat(memberRepository.findByEmail(alice.getEmail())).isEmpty();
        assertThat(payloads).as("세션 %s 가 삭제 목록에 있어야 한다", sessionId)
                .anyMatch(p -> p.matches(".*\\b" + sessionId + "\\b.*"));
    }

    private static void assertError(Throwable actual, ErrorCode expected) {
        assertThat(actual).isInstanceOf(BusinessException.class);
        assertThat(((BusinessException) actual).getErrorCode()).isEqualTo(expected);
    }

    private Member member(String username) {
        return memberRepository.saveAndFlush(Member.builder()
                .email(username + "@test.local").username(username).password("x")
                .selectedPersona(SelectedPersona.BEGINNER).role(UserRole.USER).build());
    }

    private Long exercise() {
        Category category = categoryRepository.saveAndFlush(Category.builder().name(CATEGORY).build());
        return exercisesRepository.saveAndFlush(Exercise.builder().name("옛읽기").category(category)
                .expectedDurationMinutes(15).analysisSupported(true).build()).getId();
    }

    /** {@code first} 가 커밋하기 전에 {@code second} 를 시작해, 잠금을 기다리는 것을 본 뒤 커밋한다. {@code second} 의 예외(없으면 null). */
    private Throwable overlap(String table, Runnable first, Runnable second) throws Exception {
        CompletableFuture<Void> waiting = new TransactionTemplate(transactionManager).execute(tx -> {
            first.run();
            tx.flush();
            CompletableFuture<Void> f = CompletableFuture.runAsync(second);
            awaitLockWait(table);
            return f;
        });
        try {
            waiting.get(30, TimeUnit.SECONDS);
            return null;
        } catch (ExecutionException e) {
            return e.getCause();
        }
    }

    /** 조회에 PROCESS 권한이 필요해 root 로 붙는다. */
    private void awaitLockWait(String table) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        try (Connection root = DriverManager.getConnection(MYSQL.getJdbcUrl(), "root", MYSQL.getPassword());
             PreparedStatement ps = root.prepareStatement(
                     "SELECT COUNT(*) FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks l"
                             + " ON l.ENGINE_LOCK_ID = w.REQUESTING_ENGINE_LOCK_ID WHERE l.OBJECT_NAME = ?")) {
            ps.setString(1, table);
            while (System.nanoTime() < deadline) {
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    if (rs.getInt(1) > 0) return;
                }
                Thread.sleep(20);
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        throw new IllegalStateException(table + " 행 잠금을 기다리는 트랜잭션이 없다");
    }
}
