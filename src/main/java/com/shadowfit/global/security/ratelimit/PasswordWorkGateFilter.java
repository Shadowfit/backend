package com.shadowfit.global.security.ratelimit;

import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.global.error.ErrorResponseDto;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * 비밀번호를 계산하는 요청을 <b>서버 전체에서 동시에 몇 개까지</b> 처리할지 정한다 (#1360).
 *
 * <p>BCrypt 는 일부러 CPU 를 많이 쓰고, 로그인은 DB 연결을 쥔 채 그 계산을 한다. 여러 IP 에서 로그인이 몰리면 IP 마다 거는
 * 한도({@link AuthRateLimitFilter})로는 막지 못하고, 로그인들이 DB 연결을 모두 차지해 운동 저장과 조회가 기다린다.
 * 그래서 <b>DB 연결을 잡기 전에</b> 여기서 줄을 세운다. 측정: loadtest/results/login-burst-2027-01-01
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 11)   // IP 한도 다음 — 이미 막힌 요청은 줄에 서지 않는다
public class PasswordWorkGateFilter extends OncePerRequestFilter {

    private static final Set<String> PATHS = Set.of("/member/login", "/member/signup", "/member/password/reset");

    private final ObjectMapper objectMapper;
    private final Semaphore slots;
    private final int maxWaiting;
    private final long waitMs;

    public PasswordWorkGateFilter(ObjectMapper objectMapper,
                                  @Value("${security.password-gate.permits:2}") int permits,
                                  @Value("${security.password-gate.max-waiting:40}") int maxWaiting,
                                  @Value("${security.password-gate.wait-ms:3000}") long waitMs) {
        this.objectMapper = objectMapper;
        this.slots = permits > 0 ? new Semaphore(permits, true) : null;
        this.maxWaiting = maxWaiting;
        this.waitMs = waitMs;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return slots == null || !"POST".equalsIgnoreCase(request.getMethod())
                || !PATHS.contains(UrlPathHelper.defaultInstance.getPathWithinApplication(request));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!enter()) {
            reject(response);
            return;
        }
        try {
            chain.doFilter(request, response);
        } finally {
            slots.release();
        }
    }

    private boolean enter() {
        try {
            if (slots.tryAcquire(0, TimeUnit.MILLISECONDS)) {   // 인자 없는 tryAcquire() 는 줄을 새치기한다
                return true;
            }
            if (slots.getQueueLength() >= maxWaiting) {
                return false;   // 기다려도 제시간에 차례가 안 온다. 톰캣 스레드만 붙잡는다
            }
            return slots.tryAcquire(waitMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private void reject(HttpServletResponse response) throws IOException {
        ErrorCode code = ErrorCode.TOO_MANY_AUTH_REQUESTS;
        log.warn("비밀번호를 확인하는 요청이 몰려 돌려보낸다 — 대기 {}건", slots.getQueueLength());
        response.setStatus(code.getStatus());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(Math.max(1, waitMs / 1000)));
        response.getWriter().write(objectMapper.writeValueAsString(ErrorResponseDto.of(code)));
    }
}
