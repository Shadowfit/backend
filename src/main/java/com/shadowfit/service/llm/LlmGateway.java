package com.shadowfit.service.llm;

import com.shadowfit.global.observability.LlmMetrics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * LLM 을 부르는 유일한 입구 (#1680) — 설정한 제공자 고르기, 하루 상한, 비용·지연 기록.
 * 제공자를 바꾸는 것은 {@code llm.provider} 한 줄이다. 누가 썼는지는 {@link LlmResult#model()} 로 저장 행에 남긴다.
 */
@Slf4j
@Component
public class LlmGateway {

    private final LlmClient client;
    private final LlmBudget budget;
    private final LlmMetrics metrics;

    public LlmGateway(List<LlmClient> clients, LlmProperties properties, LlmBudget budget, LlmMetrics metrics) {
        this.client = clients.stream().filter(c -> c.provider().equals(properties.getProvider())).findFirst()
                .orElseThrow(() -> new IllegalStateException("llm.provider 가 없는 제공자다: " + properties.getProvider()
                        + " (쓸 수 있는 것: " + clients.stream().map(LlmClient::provider).toList() + ")"));
        this.budget = budget;
        this.metrics = metrics;
    }

    public boolean isEnabled() {
        return client.isEnabled();
    }

    public String model() {
        return client.model();
    }

    /**
     * @param useCase 어디에 쓰나 — 지표 라벨. 회원이나 입력에서 온 값을 넣지 않는다
     * @throws LlmBudgetExceededException 오늘 상한에 닿았다
     * @throws LlmTransportException      다시 보내면 될 수 있다
     * @throws LlmRejectedException       다시 보내도 같다(꺼져 있을 때 포함)
     */
    public LlmResult generate(String useCase, LlmRequest request) {
        if (!client.isEnabled()) {
            throw new LlmRejectedException("LLM 이 꺼져 있다 — " + client.provider() + " 의 키가 없다");
        }
        if (!budget.tryReserveCall()) {
            metrics.call(client.provider(), useCase, "budget");
            throw new LlmBudgetExceededException("오늘 LLM 호출·비용 상한에 닿았다");
        }
        long start = System.nanoTime();
        String outcome = "error";
        try {
            LlmResult result = client.generate(request);
            outcome = "ok";
            recordCost(useCase, client.costMicroUsd(result));
            return result;
        } catch (LlmTransportException e) {
            outcome = "transport-error";
            throw e;
        } catch (LlmRejectedException e) {
            outcome = "rejected";
            throw e;
        } finally {
            metrics.call(client.provider(), useCase, outcome);
            metrics.latency(client.provider(), Duration.ofNanos(System.nanoTime() - start));
        }
    }

    /** 이미 받은 답은 비용을 못 적었다고 버리지 않는다. 호출 수 상한은 그대로 걸려 있다. */
    private void recordCost(String useCase, long microUsd) {
        metrics.cost(client.provider(), useCase, microUsd);
        try {
            budget.addCost(microUsd);
        } catch (RuntimeException e) {
            log.error("LLM 비용을 적지 못함 — {} 마이크로달러", microUsd, e);
        }
    }
}
