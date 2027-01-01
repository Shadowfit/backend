package com.shadowfit.global.observability;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;

/** LLM 호출 공통 지표 (#1680) — 제공자를 바꿨을 때 같은 이름으로 비교한다. 주간 리포트만의 지표는 {@link WeeklyReportMetrics}. */
@Component
public class LlmMetrics {

    private static final String CALL = "shadowfit.llm.call";
    private static final String LATENCY = "shadowfit.llm.latency";
    private static final String COST = "shadowfit.llm.cost.usd";

    private final MeterRegistry registry;

    public LlmMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    /** @param outcome ok / transport-error / rejected / budget(상한에 닿아 안 부름) / error */
    public void call(String provider, String useCase, String outcome) {
        registry.counter(CALL, "provider", provider, "use", useCase, "outcome", outcome).increment();
    }

    /** 실패 포함 왕복 시간. */
    public void latency(String provider, Duration duration) {
        Timer.builder(LATENCY).tag("provider", provider).publishPercentiles(0.5, 0.95)
                .register(registry).record(duration);
    }

    /** 토큰 수 × 설정한 단가로 계산한 값이다. 실제 청구액이 아니다. */
    public void cost(String provider, String useCase, long microUsd) {
        registry.counter(COST, "provider", provider, "use", useCase).increment(microUsd / 1_000_000.0);
    }
}
