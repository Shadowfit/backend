package com.shadowfit.integration;

import com.shadowfit.dto.login.CustomUserInfoDto;
import com.shadowfit.global.security.jwt.JwtUtil;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.repository.member.MemberRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 톰캣이 읽지 못하는 파라미터(이름이 없거나 UTF-8 이 깨짐)는 500 이 아니라 400 이어야 한다.
 *
 * <p>Spring Boot 4 와 함께 온 톰캣 11 은 이런 파라미터를 조용히 버리지 않고, 파라미터를 읽는 순간 예외를 던진다.
 * 받아 주는 핸들러가 없어 쿼리를 읽는 조회 API 가 모두 500 을 냈다(2026-12-25, CI 의 계약 시험이 찾음).
 *
 * <p>MockMvc 로는 재현되지 않는다 — 톰캣의 파라미터 해석을 거치지 않는다. 그래서 실제 포트를 연다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DisplayName("읽을 수 없는 파라미터는 400")
class BrokenParameterStatusTest {

    private static final String EMAIL = "broken-param@test.com";

    @Value("${local.server.port}") private int port;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private MemberRepository memberRepository;

    private final HttpClient http = HttpClient.newHttpClient();
    private Member admin;
    private String token;

    @BeforeEach
    void setUp() {
        admin = memberRepository.saveAndFlush(Member.builder()
                .email(EMAIL).username("brokenparam").password("dummy").role(UserRole.ADMIN).build());
        token = jwtUtil.createAccessToken(CustomUserInfoDto.builder().email(EMAIL).role(UserRole.ADMIN).build());
    }

    @AfterEach
    void tearDown() {
        memberRepository.delete(admin);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"/admin/members?=false", "/admin/members?page=0&=1", "/admin/members?page=%FF",
            "/reports/daily?=false", "/notifications?=false", "/groups/1/feed?=1"})
    @DisplayName("쿼리")
    void brokenQuery(String path) throws Exception {
        assertThat(send(request(path).GET())).isEqualTo(400);
    }

    @Test
    @DisplayName("multipart 요청의 깨진 쿼리")
    void brokenQueryOnMultipart() throws Exception {
        String body = "--b\r\nContent-Disposition: form-data; name=\"sessionId\"\r\n\r\n1\r\n--b--\r\n";
        assertThat(send(request("/groups/1/shares?=1").header("Content-Type", "multipart/form-data; boundary=b")
                .POST(HttpRequest.BodyPublishers.ofString(body)))).isEqualTo(400);
    }

    @Test
    @DisplayName("정상 쿼리는 그대로 200")
    void normalQuery() throws Exception {
        assertThat(send(request("/admin/members?page=0").GET())).isEqualTo(200);
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).header("Authorization", "Bearer " + token);
    }

    private int send(HttpRequest.Builder request) throws Exception {
        return http.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }
}
