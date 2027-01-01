package com.shadowfit.global.security.ratelimit;

import com.shadowfit.global.security.config.JacksonConfig;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.ObjectMapper;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("한 IP 의 동시 요청 제한 (#1218)")
class ConcurrentRequestLimitFilterTest {

    private static final ObjectMapper MAPPER = JacksonConfig.createMapper();

    private static MockHttpServletResponse call(ConcurrentRequestLimitFilter filter, String ip, FilterChain chain) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/goals");
        request.setRemoteAddr(ip);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain);
        return response;
    }

    @Test
    @DisplayName("한도를 채운 IP 만 429 를 받고, 끝나면 다시 받으며, 센 것은 남지 않는다")
    void limitsOnlyTheBusyIp() throws Exception {
        ConcurrentRequestLimitFilter filter = new ConcurrentRequestLimitFilter(1, MAPPER);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<MockHttpServletResponse> slow = pool.submit(() -> call(filter, "10.0.0.1", (req, res) -> {
                entered.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();

            MockHttpServletResponse rejected = call(filter, "10.0.0.1", (req, res) -> { });
            assertThat(rejected.getStatus()).isEqualTo(429);
            assertThat(rejected.getHeader("Retry-After")).isEqualTo("1");
            assertThat(call(filter, "10.0.0.2", (req, res) -> { }).getStatus()).isEqualTo(200);

            release.countDown();
            slow.get(10, TimeUnit.SECONDS);
        }
        assertThat(call(filter, "10.0.0.1", (req, res) -> { }).getStatus()).isEqualTo(200);
        assertThat(filter.trackedIps()).isZero();
    }

    @Test
    @DisplayName("요청이 예외로 끝나도 자리를 돌려준다")
    void releasesOnException() {
        ConcurrentRequestLimitFilter filter = new ConcurrentRequestLimitFilter(1, MAPPER);
        assertThatThrownBy(() -> call(filter, "10.0.0.1", (req, res) -> {
            throw new IllegalStateException("x");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(filter.trackedIps()).isZero();
    }
}
