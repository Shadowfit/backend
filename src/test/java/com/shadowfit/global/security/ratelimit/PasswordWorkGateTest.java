package com.shadowfit.global.security.ratelimit;

import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.global.error.RateLimitExceededException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("PasswordWorkGate — 비밀번호 계산을 서버 전체에서 줄 세운다 (#1360)")
@Timeout(20)
class PasswordWorkGateTest {

    /** 자리 하나를 붙잡은 채 body 를 실행한다. */
    private static void whileBusy(PasswordWorkGate gate, Runnable body) throws Exception {
        CountDownLatch inside = new CountDownLatch(1), leave = new CountDownLatch(1);
        CompletableFuture<String> holder = CompletableFuture.supplyAsync(() -> gate.run(() -> {
            inside.countDown();
            try { leave.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            return "끝";
        }));
        assertThat(inside.await(5, TimeUnit.SECONDS)).isTrue();
        try { body.run(); } finally { leave.countDown(); }
        assertThat(holder.get(5, TimeUnit.SECONDS)).isEqualTo("끝");
    }

    private static void assertRejected(PasswordWorkGate gate) {
        assertThatThrownBy(() -> gate.run(() -> "실행되면 안 된다"))
                .isInstanceOfSatisfying(RateLimitExceededException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.TOO_MANY_AUTH_REQUESTS);
                    assertThat(e.getRetryAfterSeconds()).isPositive();
                });
    }

    @Test
    @DisplayName("기다려도 자리가 안 나면 거절하고, 자리가 나면 다시 받는다")
    void rejectsWhenBusy() throws Exception {
        PasswordWorkGate gate = new PasswordWorkGate(1, 10, 50);
        whileBusy(gate, () -> assertRejected(gate));
        assertThat(gate.run(() -> "ok")).isEqualTo("ok");
    }

    @Test
    @DisplayName("줄이 다 차면 기다리지 않고 바로 거절한다")
    void rejectsImmediatelyWhenQueueIsFull() throws Exception {
        PasswordWorkGate gate = new PasswordWorkGate(1, 0, 60_000);
        whileBusy(gate, () -> assertRejected(gate));
    }

    @Test
    @DisplayName("처리 중에 오류가 나도 자리를 돌려준다")
    void releasesOnFailure() {
        PasswordWorkGate gate = new PasswordWorkGate(1, 10, 50);
        assertThatThrownBy(() -> gate.run(() -> { throw new IllegalStateException("x"); })).isInstanceOf(IllegalStateException.class);
        assertThat(gate.run(() -> "ok")).isEqualTo("ok");
    }

    @Test
    @DisplayName("0 이면 제한하지 않는다")
    void zeroTurnsItOff() throws Exception {
        PasswordWorkGate gate = new PasswordWorkGate(0, 0, 0);
        whileBusy(gate, () -> assertThat(gate.run(() -> "ok")).isEqualTo("ok"));
    }
}
