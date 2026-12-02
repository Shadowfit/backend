package com.shadowfit.integration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;

/**
 * 응답 보안 헤더와 CORS 기본값 (보안 점검 2026-12-02) — 실제 시큐리티 체인을 지난다.
 *
 * <p>테스트 프로파일은 {@code cors.allowed-origins} 를 안 준다 = base 와 같은 «불허» 상태다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@DisplayName("보안 헤더 · CORS 기본값")
class SecurityHeadersIntegrationTest {

    @Autowired private MockMvc mockMvc;

    @Test
    @DisplayName("API 응답에 CSP 가 붙는다 — 아무것도 불러오지 못하고 프레임에도 못 들어간다")
    void cspOnApiResponses() throws Exception {
        mockMvc.perform(get("/health"))
                .andExpect(header().string("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'"))
                // Spring Security 기본 헤더는 그대로 남는다
                .andExpect(header().string("X-Content-Type-Options", "nosniff"));
    }

    @Test
    @DisplayName("인증 실패(401) 응답에도 CSP 가 붙는다")
    void cspOnUnauthorized() throws Exception {
        mockMvc.perform(get("/members/me"))
                .andExpect(header().exists("Content-Security-Policy"));
    }

    @Test
    @DisplayName("Swagger 경로에는 CSP 를 붙이지 않는다 — 붙이면 dev 에서 Swagger UI 가 안 뜬다")
    void noCspOnSwagger() throws Exception {
        mockMvc.perform(get("/swagger-ui/index.html"))
                .andExpect(header().doesNotExist("Content-Security-Policy"));
    }

    @Test
    @DisplayName("허용 출처가 비어 있으면 다른 출처의 preflight 에 허용 헤더가 안 나간다")
    void corsClosedByDefault() throws Exception {
        mockMvc.perform(options("/member/login")
                        .header(HttpHeaders.ORIGIN, "https://evil.example")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST"))
                .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
    }
}
