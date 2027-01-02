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
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 한 IP 가 동시에 차지할 수 있는 요청 처리 스레드 수를 제한한다 (#1218).
 *
 * <p>본문을 아주 천천히 보내는 연결은 본문을 다 받을 때까지 톰캣 스레드를 하나씩 쥔다. 제한이 없으면 한 곳에서 연결
 * 200개(톰캣 기본 스레드 수)만 열어도 모두가 응답을 받지 못한다. 그래서 본문을 읽기 전인 필터에서 센다.
 * AI 쪽은 nginx 의 {@code limit_conn} 이 같은 일을 한다.
 *
 * <p>스레드를 놓으면 세지 않는다 — SSE 와 WebSocket 처럼 오래 열려 있는 연결은 들어가지 않는다.
 * IP 를 읽는 방식과 프록시 뒤에서의 주의점은 {@link AuthRateLimitFilter} 와 같다.
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 9)   // CorrelationIdFilter 다음, AuthRateLimitFilter 앞
public class ConcurrentRequestLimitFilter extends OncePerRequestFilter {

    private final int perIp;
    private final ObjectMapper objectMapper;
    private final ConcurrentHashMap<String, Integer> running = new ConcurrentHashMap<>();

    public ConcurrentRequestLimitFilter(@Value("${security.concurrent-requests.per-ip:50}") int perIp, ObjectMapper objectMapper) {
        this.perIp = perIp;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        if (perIp <= 0) {
            filterChain.doFilter(request, response);
            return;
        }
        String ip = request.getRemoteAddr();
        try {
            if (running.merge(ip, 1, Integer::sum) > perIp) {
                reject(response);
                return;
            }
            filterChain.doFilter(request, response);
        } finally {
            running.computeIfPresent(ip, (key, count) -> count > 1 ? count - 1 : null);
        }
    }

    int trackedIps() {
        return running.size();
    }

    private void reject(HttpServletResponse response) throws IOException {
        log.warn("한 IP 의 동시 요청 제한 초과 — 한도 {}개", perIp);   // IP 는 남기지 않는다
        ErrorCode code = ErrorCode.TOO_MANY_AUTH_REQUESTS;
        response.setStatus(code.getStatus());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setHeader(HttpHeaders.RETRY_AFTER, "1");
        response.setHeader(HttpHeaders.CONNECTION, "close");   // 남은 본문을 기다리지 않고 끊는다
        response.getWriter().write(objectMapper.writeValueAsString(ErrorResponseDto.of(code)));
    }
}
