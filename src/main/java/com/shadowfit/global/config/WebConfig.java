package com.shadowfit.global.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Arrays;
import java.util.List;

/**
 * CORS 설정 — 허용 출처는 {@code cors.allowed-origins} 로 받는다 (보안 점검 2026-12-02).
 *
 * <p>프로파일 규약(application.yml 머리말)을 따른다.
 * <ul>
 *   <li><b>base</b>: 비어 있음 = 다른 출처의 브라우저 요청을 허용하지 않는다(어디서 돌아도 안전한 쪽).
 *       모바일 앱은 브라우저가 아니라 CORS 를 안 탄다.</li>
 *   <li><b>dev</b>: {@code *} — Expo 웹·로컬 도구 편의.</li>
 *   <li><b>prod</b>: {@code CORS_ALLOWED_ORIGINS} 필수. 안 주면 플레이스홀더가 안 풀려 <b>기동이 실패</b>하고,
 *       비워 두거나 {@code *} 를 넣어도 여기서 기동을 막는다 — 설정 누락이 «관리자 웹이 조용히 깨짐» 이나
 *       «전부 허용» 으로 새지 않게.</li>
 * </ul>
 *
 * <p>위험도는 낮다는 점을 같이 적어 둔다 — 인증이 쿠키가 아니라 Bearer 헤더라, 다른 사이트가 사용자
 * 브라우저로 이 API 를 불러도 토큰을 실을 수 없다. 이 제한은 운영 기본값을 갖추는 것이다.
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final String[] allowedOrigins;

    public WebConfig(@Value("${cors.allowed-origins:}") String allowedOrigins, Environment env) {
        this.allowedOrigins = parse(allowedOrigins);
        if (env.acceptsProfiles(Profiles.of("prod"))) {
            requireExplicitOrigins(this.allowedOrigins);
        }
    }

    static String[] parse(String raw) {
        if (raw == null) {
            return new String[0];
        }
        return Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toArray(String[]::new);
    }

    static void requireExplicitOrigins(String[] origins) {
        if (origins.length == 0) {
            throw new IllegalStateException(
                    "운영(prod)에서는 CORS_ALLOWED_ORIGINS 가 필요하다 — 관리자 웹 주소를 쉼표로 구분해 넣는다");
        }
        if (Arrays.stream(origins).anyMatch(o -> o.contains("*"))) {
            throw new IllegalStateException(
                    "운영(prod)의 CORS_ALLOWED_ORIGINS 에 와일드카드(*)를 쓸 수 없다: " + List.of(origins));
        }
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        if (allowedOrigins.length == 0) {
            // 매핑을 안 만들면 CORS 응답 헤더가 안 붙고, 브라우저가 다른 출처 요청을 막는다.
            return;
        }
        registry.addMapping("/**")
                .allowedOriginPatterns(allowedOrigins)
                // PATCH 는 실제 엔드포인트 6곳이 쓴다 (세션 종료 · TTS 설정 · 온보딩 · 관리자 운동 3종).
                // 빠져 있으면 브라우저가 preflight 단계에서 본 요청을 아예 보내지 않는다.
                .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE")
                // 웹 빌드는 노출하지 않은 응답 헤더를 못 읽는다 — 오류 안내의 «문의 번호» 가 이 헤더다(#1506).
                .exposedHeaders(com.shadowfit.global.observability.CorrelationIds.HTTP_HEADER);
                // allowCredentials(true)를 뺐다 — 인증은 JWT Bearer 헤더뿐이고 쿠키를 어디도
                // 안 쓴다(Set-Cookie·withCredentials 전수 grep 0건). allowedOriginPatterns("*")
                // 는 Spring이 allowedOrigins("*")+credentials 조합처럼 기동 시 막아주지 않아서,
                // 이 조합이면 요청 Origin을 그대로 반사(reflect)해 "자격증명 포함 요청을 아무
                // 오리진에서나 허용"이 된다 — ai-server(FastAPI)에서 고친 것과 같은 결함이었다.
    }
}
