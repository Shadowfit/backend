package com.shadowfit.global.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/**
 * «지금» 을 빈으로 — 시각에 의존하는 로직을 테스트가 고정 시각으로 돌릴 수 있게.
 *
 * <p>첫 사용처는 {@code PatternAnalysisService}(#739 — 세션을 넣고 조회하는 사이에 주 경계를 넘으면
 * 버킷이 밀려 실패하던 테스트). 프로젝트 나머지의 {@code LocalDateTime.now()} 직접 호출을 여기로
 * 모으는 건 #640 의 범위다 — 한 번에 바꾸지 않고 필요한 곳부터 옮긴다.
 *
 * <p>옮긴 곳(#640, 2026-12-12·16): 서비스·컨트롤러·JWT(발급과 만료 검증 둘 다)·스케줄러의 «지금» 은 전부 이 빈에서 온다.
 * 일부러 남긴 것 둘 — ① 엔티티 안의 기록 시각({@code Exercise.markReference*}·{@code GroupInvitation.accept/decline}):
 * 엔티티는 빈을 못 받고, 시각을 인자로 받게 바꾸면 호출 사슬이 번지는 데 비해 분기를 정하지 않는 기록값이다.
 * ② {@code ErrorResponseDto} 의 응답 시각 — 정적 팩토리라 같은 이유. 새 코드는 {@code LocalDateTime.now()} 를 직접 쓰지 말 것.
 */
@Configuration
public class ClockConfig {

    @Bean
    public Clock clock() {
        return Clock.systemDefaultZone();
    }
}
