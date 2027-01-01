package com.shadowfit.global.security.ratelimit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("PasswordWorkGateFilter — 비밀번호 계산을 서버 전체에서 줄 세운다 (#1360)")
@Timeout(20)
class PasswordWorkGateFilterTest {

    private static PasswordWorkGateFilter gate(int permits, int maxWaiting, long waitMs) {
        return new PasswordWorkGateFilter(JsonMapper.builder().build(), permits, maxWaiting, waitMs);
    }

    private static int call(PasswordWorkGateFilter gate, String method, String path, Runnable work) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        gate.doFilter(new MockHttpServletRequest(method, path), response, (rq, rs) -> work.run());
        if (response.getStatus() == 429) {
            assertThat(response.getHeader("Retry-After")).isNotNull();
            assertThat(response.getContentAsString()).contains("A008");
        }
        return response.getStatus();
    }

    /** 자리 하나를 붙잡은 채 body 를 실행한다. */
    private static void whileBusy(PasswordWorkGateFilter gate, ThrowingRunnable body) throws Exception {
        CountDownLatch inside = new CountDownLatch(1), leave = new CountDownLatch(1);
        CompletableFuture<Integer> holder = CompletableFuture.supplyAsync(() -> {
            try {
                return call(gate, "POST", "/member/login", () -> {
                    inside.countDown();
                    try { leave.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                });
            } catch (Exception e) { throw new IllegalStateException(e); }
        });
        assertThat(inside.await(5, TimeUnit.SECONDS)).isTrue();
        try { body.run(); } finally { leave.countDown(); }
        assertThat(holder.get(5, TimeUnit.SECONDS)).isEqualTo(200);
    }

    private interface ThrowingRunnable { void run() throws Exception; }

    @Test
    @DisplayName("자리가 안 나면 429 로 돌려보내고, 다른 경로는 막지 않는다")
    void rejectsWhenBusyButOnlyPasswordPaths() throws Exception {
        PasswordWorkGateFilter gate = gate(1, 10, 50);
        whileBusy(gate, () -> {
            assertThat(call(gate, "POST", "/member/login", () -> { })).isEqualTo(429);
            assertThat(call(gate, "POST", "/member/signup", () -> { })).isEqualTo(429);
            assertThat(call(gate, "POST", "/member/reissue", () -> { })).isEqualTo(200);
            assertThat(call(gate, "GET", "/sessions/active", () -> { })).isEqualTo(200);
        });
        assertThat(call(gate, "POST", "/member/login", () -> { })).isEqualTo(200);
    }

    @Test
    @DisplayName("줄이 다 차면 기다리지 않고 바로 돌려보낸다")
    void rejectsImmediatelyWhenQueueIsFull() throws Exception {
        PasswordWorkGateFilter gate = gate(1, 0, 60_000);
        whileBusy(gate, () -> assertThat(call(gate, "POST", "/member/login", () -> { })).isEqualTo(429));
    }

    @Test
    @DisplayName("처리 중에 오류가 나도 자리를 돌려준다")
    void releasesOnFailure() throws Exception {
        PasswordWorkGateFilter gate = gate(1, 10, 50);
        assertThatThrownBy(() -> call(gate, "POST", "/member/login", () -> { throw new IllegalStateException("x"); }));
        assertThat(call(gate, "POST", "/member/login", () -> { })).isEqualTo(200);
    }

    @Test
    @DisplayName("0 이면 제한하지 않는다")
    void zeroTurnsItOff() throws Exception {
        PasswordWorkGateFilter gate = gate(0, 0, 0);
        whileBusy(gate, () -> assertThat(call(gate, "POST", "/member/login", () -> { })).isEqualTo(200));
    }
}
