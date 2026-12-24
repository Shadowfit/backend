package com.shadowfit.integration;

import com.shadowfit.dto.login.CustomUserInfoDto;
import com.shadowfit.global.security.jwt.JwtUtil;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.repository.member.MemberRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 이름이 빈 쿼리 값({@code ?=false})이 500 이 아니라 400 으로 나가는지 본다.
 *
 * <p>Tomcat 11(Boot 4)은 이런 쿼리를 읽는 순간 예외를 던진다. Tomcat 10 은 그 값만 버리고 계속했다.
 * MockMvc 는 Tomcat 을 거치지 않아 이 문제를 못 본다 — 그래서 실제 서버를 띄운다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DisplayName("이름이 빈 쿼리 값은 400")
class UnnamedQueryParamTest {

    @LocalServerPort private int port;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private MemberRepository memberRepository;

    private Member admin;
    private String token;

    @BeforeEach
    void setUp() {
        admin = memberRepository.saveAndFlush(Member.builder()
                .email("unnamed-query@test.com").username("unnamedq").password("dummy")
                .role(UserRole.ADMIN).build());
        token = jwtUtil.createAccessToken(CustomUserInfoDto.builder()
                .email(admin.getEmail()).role(admin.getRole()).build());
    }

    @AfterEach
    void tearDown() {
        memberRepository.delete(admin);   // 실제 서버로 부르므로 @Transactional 롤백이 안 된다
    }

    /** 앞의 둘은 {@code @ModelAttribute}·{@code @RequestParam} 경로, 셋째는 정상 값과 섞인 경우다. */
    @ParameterizedTest
    @ValueSource(strings = {"/admin/members?=false", "/notifications?=false", "/admin/sessions?size=1&=x"})
    void isBadRequest(String path) throws Exception {
        HttpResponse<String> res = get(path);

        assertThat(res.statusCode()).as(res.body()).isEqualTo(400);
        assertThat(res.body()).contains("C001");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/admin/members?size=1", "/admin/members?size=1&unknown=x"})
    void normalQueryStillWorks(String path) throws Exception {
        assertThat(get(path).statusCode()).isEqualTo(200);
    }

    private HttpResponse<String> get(String path) throws Exception {
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                    .header("Authorization", "Bearer " + token).build(), HttpResponse.BodyHandlers.ofString());
        }
    }
}
