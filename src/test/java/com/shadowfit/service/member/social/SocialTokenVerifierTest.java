package com.shadowfit.service.member.social;

import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Jwks;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

import java.security.KeyPair;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@DisplayName("소셜 토큰 검증 — 우리 앱에 발급된 유효한 토큰만 받는다")
class SocialTokenVerifierTest {

    private static final Instant NOW = Instant.parse("2026-12-30T00:00:00Z");
    private static final String KAKAO = "https://kapi.kakao.com";

    private final KeyPair keys = Jwts.SIG.RS256.keyPair().build();
    private final SocialProperties properties = new SocialProperties();
    private MockRestServiceServer server;
    private GoogleTokenVerifier google;
    private KakaoClient kakao;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        RestClient client = builder.build();
        properties.getGoogle().setClientIds(List.of("our-client"));
        properties.getKakao().setAppId("1234");
        properties.getKakao().setAdminKey("admin");
        google = new GoogleTokenVerifier(properties, client, Clock.fixed(NOW, ZoneOffset.UTC));
        kakao = new KakaoClient(properties, client, new ObjectMapper());
    }

    @Test
    @DisplayName("구글 — 정상 토큰")
    void google_valid() {
        servesJwks();
        SocialIdentity identity = google.verify(token(b -> { }));

        assertThat(identity.providerUserId()).isEqualTo("sub-1");
        assertThat(identity.email()).isEqualTo("a@gmail.com");
        assertThat(identity.emailVerified()).isTrue();
    }

    @Test
    @DisplayName("구글 — 남의 앱(aud)·다른 발급자·만료·exp 없음·다른 키의 서명은 거절")
    void google_rejects() {
        servesJwks();
        rejected(token(b -> b.audience().clear().add("other-client")));
        rejected(token(b -> b.issuer("https://evil.example")));
        rejected(token(b -> b.expiration(Date.from(NOW.minusSeconds(1)))));
        rejected(token(b -> b.expiration(null)));
        rejected(token(b -> b.signWith(Jwts.SIG.RS256.keyPair().build().getPrivate(), Jwts.SIG.RS256)));
        rejected("not-a-jwt");
    }

    @Test
    @DisplayName("구글 — 클라이언트 ID 설정이 없으면 503")
    void google_unconfigured() {
        properties.getGoogle().setClientIds(List.of());

        assertCode(() -> google.verify("x"), ErrorCode.SOCIAL_LOGIN_UNAVAILABLE);
    }

    @Test
    @DisplayName("카카오 — 정상 토큰, 확인 안 된 이메일은 표시된다")
    void kakao_valid() {
        json("/v1/user/access_token_info", "{\"id\":77,\"app_id\":1234}");
        json("/v2/user/me", "{\"id\":77,\"kakao_account\":{\"email\":\"a@kakao.com\","
                + "\"is_email_valid\":true,\"is_email_verified\":false}}");

        SocialIdentity identity = kakao.verify("t");

        assertThat(identity.providerUserId()).isEqualTo("77");
        assertThat(identity.emailVerified()).isFalse();
    }

    @Test
    @DisplayName("카카오 — 남의 앱에 발급된 토큰은 사용자 정보를 읽기 전에 거절")
    void kakao_otherApp() {
        json("/v1/user/access_token_info", "{\"id\":77,\"app_id\":9999}");

        assertCode(() -> kakao.verify("t"), ErrorCode.SOCIAL_TOKEN_INVALID);
        server.verify();
    }

    @Test
    @DisplayName("카카오 — 만료 토큰은 401, 카카오 장애는 503")
    void kakao_errors() {
        server.expect(requestTo(KAKAO + "/v1/user/access_token_info")).andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        server.expect(requestTo(KAKAO + "/v1/user/access_token_info")).andRespond(withStatus(HttpStatus.BAD_GATEWAY));

        assertCode(() -> kakao.verify("t"), ErrorCode.SOCIAL_TOKEN_INVALID);
        assertCode(() -> kakao.verify("t"), ErrorCode.SOCIAL_LOGIN_UNAVAILABLE);
    }

    @Test
    @DisplayName("카카오 연결 해제 — 이미 끊긴 회원은 성공, 다른 오류는 예외(재시도)")
    void kakao_unlink() {
        server.expect(requestTo(KAKAO + "/v1/user/unlink")).andRespond(withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON).body("{\"code\":-101}"));
        server.expect(requestTo(KAKAO + "/v1/user/unlink")).andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        kakao.unlink("77");
        assertThatThrownBy(() -> kakao.unlink("77")).isInstanceOf(RuntimeException.class);
    }

    private void servesJwks() {
        var jwk = Jwks.builder().key((RSAPublicKey) keys.getPublic()).id("k1").build();
        String body = "{\"keys\":[" + Jwks.json(jwk) + "]}";
        server.expect(ExpectedCount.once(), requestTo(properties.getGoogle().getJwksUrl()))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
    }

    private void json(String path, String body) {
        server.expect(requestTo(KAKAO + path)).andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
    }

    private String token(Consumer<JwtBuilder> change) {
        JwtBuilder builder = Jwts.builder().header().keyId("k1").and()
                .issuer("https://accounts.google.com").subject("sub-1")
                .audience().add("our-client").and()
                .claim("email", "a@gmail.com").claim("email_verified", true)
                .expiration(Date.from(NOW.plusSeconds(600)))
                .signWith(keys.getPrivate(), Jwts.SIG.RS256);
        change.accept(builder);
        return builder.compact();
    }

    private void rejected(String token) {
        assertCode(() -> google.verify(token), ErrorCode.SOCIAL_TOKEN_INVALID);
    }

    private static void assertCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, ErrorCode code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(code));
    }
}
