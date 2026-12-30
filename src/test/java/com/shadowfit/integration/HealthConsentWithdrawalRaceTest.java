package com.shadowfit.integration;

import com.shadowfit.support.MySqlContainerSupport;
import com.shadowfit.dto.consent.ConsentItemDto;
import com.shadowfit.dto.onboarding.OnboardingRequestDto;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.model.member.ConsentType;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.model.member.WorkoutLevel;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.service.member.ConsentService;
import com.shadowfit.service.member.HealthConsentWithdrawalService;
import com.shadowfit.service.member.HealthWithdrawalReplayService;
import com.shadowfit.service.member.MemberService;
import com.shadowfit.service.member.OnboardingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 탈퇴하지 않고 건강정보 동의만 거두기(#1512) — 실제 MySQL. UNIQUE 의 NULL 처리와 행 락은 H2 로 볼 수 없다. */
@SpringBootTest(properties = {"scheduling.enabled=false", "spring.grpc.server.enabled=false"})
@ActiveProfiles("race")
@DisplayName("건강정보 동의 철회")
class HealthConsentWithdrawalRaceTest extends MySqlContainerSupport {

    @Autowired MemberRepository members;
    @Autowired ConsentService consents;
    @Autowired HealthConsentWithdrawalService withdrawals;
    @Autowired HealthWithdrawalReplayService replay;
    @Autowired OnboardingService onboarding;
    @Autowired MemberService memberService;
    @Autowired JdbcTemplate jdbc;

    private Long id;
    private String email;

    @BeforeEach
    void setUp() {
        String u = "hw" + System.nanoTime() % 1_000_000_000L;
        email = u + "@test.com";
        id = members.saveAndFlush(Member.builder().email(email).username(u).password("x").role(UserRole.USER).build()).getId();
        agree();
        save(WorkoutLevel.EXPERT, 170.0, 70.0);
        jdbc.update("INSERT INTO exercise_sessions (member_id, exercise_id, start_time, end_time, status, total_reps, avg_sync_rate, calories_burned) "
                + "SELECT ?, MIN(id), '2026-01-05 10:00:00', '2026-01-05 10:10:00', 'COMPLETED', 12, 80, 36.75 FROM exercises", id);
        jdbc.update("INSERT INTO daily_logs (member_id, log_date, total_exercise_time, total_calories, created_at, updated_at) "
                + "VALUES (?, '2026-01-05', 10, 36.75, NOW(), NOW())", id);
    }

    private void agree() {
        consents.record(id, List.of(new ConsentItemDto(ConsentType.HEALTH_INFO, "v1")));
    }

    private void save(WorkoutLevel level, Double height, Double weight) {
        onboarding.updateOnboarding(email, OnboardingRequestDto.builder().workoutLevel(level).height(height).weight(weight).build());
    }

    private Map<String, Object> user() {
        return jdbc.queryForMap("SELECT height, weight, workout_level, onboarding_completed FROM users WHERE id = ?", id);
    }

    private void assertHealthGone() {
        assertThat(user()).containsEntry("height", null).containsEntry("weight", null).containsEntry("workout_level", null);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM exercise_sessions WHERE member_id = ? AND calories_burned IS NOT NULL", Integer.class, id)).isZero();
        assertThat(jdbc.queryForObject("SELECT SUM(total_calories) FROM daily_logs WHERE member_id = ?", Double.class, id)).isZero();
    }

    private static void assertRefused(Runnable r) {
        assertThatThrownBy(r::run).isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode()).isEqualTo(ErrorCode.CONSENT_HEALTH_REQUIRED);
    }

    @Test
    @DisplayName("거두면 키·몸무게·운동 수준·칼로리가 DB 에서 사라지고, 횟수·싱크로율·시간과 온보딩 완료는 남는다")
    void withdraw_erasesHealthOnly() {
        assertThat(withdrawals.withdraw(id).agreed()).noneMatch(a -> a.type() == ConsentType.HEALTH_INFO);

        assertHealthGone();
        assertThat(onboarding.readOnboarding(email).isOnboardingCompleted()).isTrue();
        Map<String, Object> s = jdbc.queryForMap("SELECT total_reps, avg_sync_rate, end_time FROM exercise_sessions WHERE member_id = ?", id);
        assertThat(s.get("total_reps")).isEqualTo(12);
        assertThat(s.get("avg_sync_rate")).isNotNull();
        assertThat(jdbc.queryForObject("SELECT total_exercise_time FROM daily_logs WHERE member_id = ?", Integer.class, id)).isEqualTo(10);
    }

    @Test
    @DisplayName("거둔 뒤에는 동의 강제가 꺼져 있어도 저장을 거절하고, 다시 동의하면 받는다. 이력은 둘 다 남는다")
    void blockedUntilAgreedAgain() {
        assertThat(consents.isEnforced()).isFalse();
        withdrawals.withdraw(id);
        withdrawals.withdraw(id); // 멱등
        assertRefused(() -> save(null, 171.0, null));
        assertRefused(() -> save(WorkoutLevel.STARTER, null, null));

        agree();
        save(WorkoutLevel.STARTER, 171.0, 71.0);
        assertThat(user().get("height")).isNotNull();
        withdrawals.withdraw(id); // 같은 버전을 두 번째로 거둬도 UNIQUE 에 안 걸린다
        assertHealthGone();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM member_consents WHERE member_id = ? AND consent_type = 'HEALTH_INFO' "
                + "AND withdrawn_at IS NOT NULL AND active IS NULL", Integer.class, id)).isEqualTo(2);
    }

    @Test
    @DisplayName("백업을 되돌려 건강정보와 옛 동의가 돌아와도 다시 지운다 — 동의를 거두지 않은 회원은 건드리지 않는다")
    void replayAfterRestore() {
        withdrawals.withdraw(id);
        // 덤프에는 거두기 전 상태가 있고, 철회 기록은 S3 에서 다시 부어진다
        jdbc.update("UPDATE users SET height = 170, weight = 70, workout_level = 'EXPERT' WHERE id = ?", id);
        jdbc.update("UPDATE exercise_sessions SET calories_burned = 36.75 WHERE member_id = ?", id);
        jdbc.update("UPDATE daily_logs SET total_calories = 36.75 WHERE member_id = ?", id);
        jdbc.update("UPDATE member_consents SET withdrawn_at = NULL, active = 1 WHERE member_id = ?", id);
        Long withdrawn = id;
        setUp();
        Long other = id;

        assertThat(replay.replay()).isEqualTo(1);
        assertThat(replay.replay()).isZero();

        assertThat(user().get("height")).as("동의한 다른 회원(%s)", other).isNotNull();
        id = withdrawn;
        assertHealthGone();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM member_consents WHERE member_id = ? AND active = 1", Integer.class, id)).isZero();
    }

    @Test
    @DisplayName("거두기와 온보딩 저장이 겹쳐도 거둔 뒤에 건강정보가 남지 않는다")
    void withdrawVersusSave() throws Exception {
        for (int i = 0; i < 10; i++) {
            agree();
            CyclicBarrier start = new CyclicBarrier(2);
            Thread saver = new Thread(() -> {
                try {
                    start.await();
                    save(WorkoutLevel.EXPERT, 180.0, 80.0);
                } catch (BusinessException expected) {
                    // 거두기가 먼저면 거절된다
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            saver.start();
            start.await();
            withdrawals.withdraw(id);
            saver.join();
            assertHealthGone();
        }
    }

    @Test
    @DisplayName("탈퇴하면 철회 기록도 함께 지워진다(FK CASCADE)")
    void deletedWithMember() {
        withdrawals.withdraw(id);
        memberService.deleteAccount(email);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM health_consent_withdrawals WHERE member_id = ?", Integer.class, id)).isZero();
    }
}
