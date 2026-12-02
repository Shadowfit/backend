package com.shadowfit.global.config;

import com.shadowfit.global.security.ws.JwtHandshakeInterceptor;
import com.shadowfit.service.group.GroupSocketHandler;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * 그룹 실시간 동기화 WebSocket 엔드포인트 등록. STOMP가 아니라 raw
 * {@link org.springframework.web.socket.WebSocketHandler}를 쓰는 이유는
 * {@code docs/decisions/sse-vs-websocket-review-depth.md}에 이미 정리돼 있다 —
 * Redis는 순수 pub/sub이지 STOMP 브로커가 아니라, 나중에 다중 인스턴스로 갈 때도
 * STOMP 브로커 릴레이보다 직접 연동이 더 맞는 방향이다.
 */
@Configuration
@EnableWebSocket
@RequiredArgsConstructor
public class WebSocketConfig implements WebSocketConfigurer {

    private final GroupSocketHandler groupSocketHandler;
    private final JwtHandshakeInterceptor jwtHandshakeInterceptor;

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(groupSocketHandler, "/ws/groups/{groupId}")
                .addInterceptors(jwtHandshakeInterceptor)
                // SockJS 폴백 없음 — 클라이언트는 프론트(React Native/Expo 등) 자체 WebSocket
                // 클라이언트를 쓰므로 브라우저 구형 폴백이 필요 없다.
                // 출처를 cors.allowed-origins 로 좁히지 않는다 (보안 점검 2026-12-02 에 검토).
                // ① 핸드셰이크 인증이 쿠키가 아니라 토큰(JwtHandshakeInterceptor)이라, 다른 사이트가 사용자
                //    브라우저로 연결해도 토큰 없이는 못 붙는다(크로스 사이트 WebSocket 탈취가 성립하지 않는다).
                // ② React Native(안드로이드)는 연결 URL 로 Origin 을 채워 보내서, 프록시 뒤에서는 그 값이
                //    관리자 웹 주소 목록과 안 맞아 앱 연결이 막힐 수 있다.
                .setAllowedOriginPatterns("*");
    }
}