package com.shadowfit.global.rpc;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * {@code /internal/**} 의 내부 토큰 확인. 맞으면 {@code ROLE_INTERNAL} 을 주고, 허용 여부는 SecurityConfig 의 규칙이 정한다 —
 * 그래서 이 필터가 경로를 잘못 읽어도 열리는 쪽이 아니라 닫히는 쪽으로 틀린다. 외부 도메인에서는 앞단(Caddyfile)이 먼저 막는다.
 */
public class InternalAuthFilter extends OncePerRequestFilter {

    private final String token;

    public InternalAuthFilter(String token) {
        this.token = token;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith(request.getContextPath() + "/internal/");
    }

    /** 처리를 다른 스레드에 넘기면 응답을 쓸 때 보안 필터를 한 번 더 지난다 — 그때도 권한이 있어야 한다. */
    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (matches(request.getHeader(HttpHeaders.AUTHORIZATION), token)) {
            SecurityContext context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                    "internal", null, AuthorityUtils.createAuthorityList("ROLE_INTERNAL")));
            SecurityContextHolder.setContext(context);
        }
        chain.doFilter(request, response);
    }

    /** 상수 시간 비교. 토큰이 비어 있으면 무조건 거절한다. */
    static boolean matches(String authHeader, String token) {
        if (authHeader == null || token == null || token.isEmpty()) {
            return false;
        }
        byte[] expected = ("Bearer " + token).getBytes(StandardCharsets.UTF_8);
        byte[] actual = authHeader.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expected, actual);
    }
}
