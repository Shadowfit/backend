package com.shadowfit.global.security.config;

import com.shadowfit.global.rpc.InternalAuthFilter;
import com.shadowfit.global.security.jwt.JwtAuthFilter;
import com.shadowfit.global.security.jwt.JwtUtil;
import com.shadowfit.service.member.CustomUserDetailsService;
import lombok.AllArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.header.writers.DelegatingRequestMatcherHeaderWriter;
import org.springframework.security.web.header.writers.StaticHeadersWriter;
import org.springframework.security.web.util.matcher.NegatedRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@AllArgsConstructor
public class SecurityConfig {
    private final CustomUserDetailsService customUserDetailsService;
    private final JwtUtil jwtUtil;
    private final CustomAccessDeniedHandler accessDeniedHandler;
    private final CustomAuthenticationEntryPoint authenticationEntryPoint;
    private final SecurityPathConfig securityPathConfig;
    private final tools.jackson.databind.ObjectMapper objectMapper;
    private final java.time.Clock clock;
    private final org.springframework.core.env.Environment environment;

    // 🔴 SecurityContextHolder 의 저장 전략을 건드리지 않는다 (이슈 #177, 2026-08-12).
    //
    // 여기 MODE_INHERITABLETHREADLOCAL 을 거는 @PostConstruct 가 있었다. "비동기 스레드로
    // SecurityContext 를 전파" 가 목적이었는데, 스레드풀에서는 그 목적을 달성하지 못한다 —
    // InheritableThreadLocal 은 값을 **자식 스레드가 생성되는 순간** 복사하지 작업이 제출될
    // 때 복사하지 않는다. ThreadPoolTaskExecutor 는 스레드를 한 번 만들어 재사용하므로,
    // 풀이 커질 때 우연히 거기 있던 요청의 신원이 워커에 박히고 이후 다른 요청의 작업이
    // 같은 워커에서 돌아도 그대로 남는다. 즉 전파가 아니라 **오염**이다.
    //
    // 지금 사고가 안 나는 이유는 아무도 안 읽기 때문이다 — SecurityContextHolder 를 쓰는
    // 곳은 JwtAuthFilter(요청 스레드에서 set)뿐이고, @Async 경로(AnalysisRequestSender ·
    // PoseDataCleanupService)는 인증 주체를 보지 않는다. 나중에 비동기에서 신원이 필요해지면
    // 전략을 바꾸는 게 아니라 필요한 값을 인자로 넘기거나 DelegatingSecurityContextExecutor
    // 처럼 **제출 시점에 복사하는** 장치를 쓸 것.

    static final String CONTENT_SECURITY_POLICY = "Content-Security-Policy";
    static final String API_CSP = "default-src 'none'; frame-ancestors 'none'";
    private static final RequestMatcher SWAGGER_PATHS = new OrRequestMatcher(
            PathPatternRequestMatcher.withDefaults().matcher("/swagger-ui/**"),
            PathPatternRequestMatcher.withDefaults().matcher("/swagger-ui.html"),
            PathPatternRequestMatcher.withDefaults().matcher("/v3/api-docs/**"));

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http,
                                           @org.springframework.beans.factory.annotation.Value("${support.email:}") String supportEmail) throws Exception {
        // CSRF 를 끄는 것은 의도다 — 인증이 Authorization Bearer 헤더(JWT)뿐이고 세션·쿠키가 없어(STATELESS),
        // 브라우저가 자동으로 실어 보내는 자격증명이 없다. CodeQL(java/spring-disabled-csrf-protection) 알림 #1 을
        // 이 이유로 오탐 처리했다(2026-12-04). 🔴 쿠키 기반 인증을 도입하면 다시 켤 것.
        http.csrf(AbstractHttpConfigurer::disable)
                .cors(Customizer.withDefaults())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS));

        http.authorizeHttpRequests(authorize -> authorize

                // 화이트리스트 (배열을 그대로 전달)
                .requestMatchers(securityPathConfig.getWhiteListArray()).permitAll()

                // 로그인·가입·재발급은 POST 만 연다 (#810). 모든 메서드를 열면 DELETE /member/login 이 /{email} 핸들러에
                // 인증 없이 닿았다. OPTIONS 는 브라우저(관리자 웹)의 CORS 사전요청이라 같이 연다.
                .requestMatchers(HttpMethod.POST, securityPathConfig.getWhitelistPostArray()).permitAll()
                .requestMatchers(HttpMethod.OPTIONS, securityPathConfig.getWhitelistPostArray()).permitAll()

                // 관리자 컨트롤러는 @PreAuthorize 도 달지만, 새로 만들 때 빠뜨려도 일반 회원에게 안 열리게 경로로 한 번 더 막는다.
                // /admin 밖의 관리자 기능(POST /exercises/{id}/reference)은 이 규칙이 못 막으므로 애너테이션이 꼭 필요하다.
                .requestMatchers("/internal/**").hasRole("INTERNAL")
                .requestMatchers("/admin/**").hasRole("ADMIN")

                // 그 외 모든 요청 인증 필요
                .anyRequest().authenticated());

        http.securityContext(context -> context
                .requireExplicitSave(false));


        // JWT 필터 추가
        http.addFilterBefore(new JwtAuthFilter(customUserDetailsService, jwtUtil, objectMapper, clock, supportEmail),
                UsernamePasswordAuthenticationFilter.class);

        // CSP (보안 점검 2026-12-02). 이 서버는 JSON·이미지만 돌려주므로 문서가 아무것도 불러오지 못하고
        // 어디에도 프레임으로 못 들어가게 한다. Spring Security 기본 헤더(X-Content-Type-Options·
        // X-Frame-Options·Cache-Control, HTTPS 면 HSTS)는 그대로 두고 이것만 더한다.
        // Swagger UI 는 스크립트·스타일을 불러와야 해서 뺀다 — base·prod 에서는 꺼져 있어(application.yml)
        // 그 경로에 응답할 핸들러가 없다.
        http.addFilterBefore(new InternalAuthFilter(environment.getProperty("internal.api.token")), JwtAuthFilter.class);
        http.headers(headers -> headers.addHeaderWriter(new DelegatingRequestMatcherHeaderWriter(
                new NegatedRequestMatcher(SWAGGER_PATHS),
                new StaticHeadersWriter(CONTENT_SECURITY_POLICY, API_CSP))));

        http.exceptionHandling(exception -> exception
                .authenticationEntryPoint(authenticationEntryPoint)
                .accessDeniedHandler(accessDeniedHandler));

        return http.build();
    }
}