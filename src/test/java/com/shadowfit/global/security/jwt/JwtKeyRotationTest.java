package com.shadowfit.global.security.jwt;

import com.shadowfit.dto.login.CustomUserInfoDto;
import com.shadowfit.model.member.UserRole;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 교체 절차(docs/19-deployment.md §2.2)의 단계마다, 배포 중 함께 뜬 두 서버가 서로의 토큰을 받는가. */
@DisplayName("JWT 서명 키 교체")
class JwtKeyRotationTest {

    private static final String OLD = "old-signing-key-for-rotation-test-0123456789-abcdef";
    private static final String NEW = "new-signing-key-for-rotation-test-0123456789-abcdef";
    private static final Instant NOW = Instant.parse("2027-01-01T00:00:00Z");
    private static final Instant UNTIL = NOW.plus(Duration.ofDays(8));
    private static final CustomUserInfoDto USER =
            CustomUserInfoDto.builder().email("rotate@test.com").role(UserRole.USER).build();

    private static JwtUtil server(String signing, String secondary, Instant now) {
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        return new JwtUtil(new JwtKeys(signing, secondary, secondary.isEmpty() ? "" : UNTIL.toString(), clock),
                1800, 604800, clock);
    }

    private static void acceptEachOther(JwtUtil a, JwtUtil b) {
        for (JwtUtil[] pair : new JwtUtil[][]{{a, b}, {b, a}}) {
            String access = pair[0].createAccessToken(USER);
            String refresh = pair[0].createRefreshToken(USER, 3);
            assertThat(pair[1].isValidToken(access)).isTrue();
            assertThat(pair[1].getUserEmail(access)).isEqualTo("rotate@test.com");
            assertThat(pair[1].isValidToken(refresh)).isTrue();
            assertThat(pair[1].isRefreshToken(refresh)).isTrue();
            assertThat(pair[1].getTokenVersion(refresh)).isEqualTo(3);
        }
    }

    @Test
    @DisplayName("새 키를 먼저 받게 하고 두 키를 맞바꾸면, 단계마다 앞뒤 서버가 서로의 토큰을 받는다")
    void twoSteps() {
        JwtUtil before = server(OLD, "", NOW);
        JwtUtil acceptsNew = server(OLD, NEW, NOW);
        JwtUtil signsNew = server(NEW, OLD, NOW);

        acceptEachOther(before, acceptsNew);
        acceptEachOther(acceptsNew, signsNew);
    }

    @Test
    @DisplayName("한 번에 바꾸면 배포 중 옛 서버가 새 토큰을 거절한다 — 두 단계로 나눈 이유")
    void oneStepBreaks() {
        String issuedByNew = server(NEW, OLD, NOW).createAccessToken(USER);

        assertThat(server(OLD, "", NOW).isValidToken(issuedByNew)).isFalse();
    }

    @Test
    @DisplayName("끝 시각이 되면 설정이 남아 있어도 보조 키로 만든 토큰을 거절한다")
    void secondaryExpires() {
        // 거절 이유가 토큰 만료가 아니라 키여야 하므로 끝 시각 직전에 발급한다
        String token = server(OLD, "", UNTIL.minusSeconds(60)).createRefreshToken(USER, 1);

        assertThat(server(NEW, OLD, UNTIL.minusSeconds(1)).isValidToken(token)).isTrue();
        assertThat(server(NEW, OLD, UNTIL).isValidToken(token)).isFalse();
        assertThat(server(OLD, "", UNTIL).isValidToken(token)).isTrue();
    }

    @Test
    @DisplayName("보조 키로 서명됐어도 만료된 토큰은 거절한다")
    void expiredTokenSignedWithSecondary() {
        String token = server(OLD, "", NOW).createAccessToken(USER);

        assertThat(server(NEW, OLD, NOW.plusSeconds(1801)).isValidToken(token)).isFalse();
    }

    @Test
    @DisplayName("둘 다 아닌 키로 만든 토큰은 거절한다")
    void unknownKey() {
        String token = server("unknown-signing-key-for-rotation-test-0123456789", "", NOW).createAccessToken(USER);

        assertThat(server(NEW, OLD, NOW).isValidToken(token)).isFalse();
        assertThat(server(NEW, OLD, NOW).isRefreshToken(token)).isFalse();
    }

    @Test
    @DisplayName("보조 키만 넣고 끝 시각을 빠뜨리거나 틀리면 서버가 뜨지 않는다. 오류에 키 값은 안 나온다")
    void untilRequired() {
        for (String until : new String[]{"", "2027-01-09", OLD}) {
            assertThatThrownBy(() -> new JwtKeys(NEW, OLD, until, Clock.systemUTC()))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("JWT_SECONDARY_SECRET_UNTIL")
                    .hasMessageNotContaining(OLD)
                    .hasNoCause();
        }
    }
}
