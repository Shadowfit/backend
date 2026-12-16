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
 * <p>옮긴 곳: 시각이 <b>분기를 정하는</b> 자리부터 — 아웃박스 선점·lease·재시도 예약({@code OutboxEventStore}, 발행기는
 * {@code store.now()}), 세션 타임아웃 판정({@code SessionTimeoutScheduler}, 2026-12-12). 기록용 시각(로그·생성 시각)은
 * 남은 순서가 뒤다.
 */
@Configuration
public class ClockConfig {

    @Bean
    public Clock clock() {
        return Clock.systemDefaultZone();
    }
}
