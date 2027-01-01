package com.shadowfit.service.llm;

import com.shadowfit.global.observability.LlmMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("LLM 입구 — 제공자는 설정으로 바꾸고, 상한에 닿으면 부르지 않는다 (#1680)")
class LlmGatewayTest {

    private static final LlmRequest REQUEST = new LlmRequest("지시", "{}", Map.of("type", "object"), 0.2);

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final LlmBudget budget = mock(LlmBudget.class);
    private final FakeClient a = new FakeClient("a");
    private final FakeClient b = new FakeClient("b");

    @BeforeEach
    void setUp() {
        when(budget.tryReserveCall()).thenReturn(true);
    }

    @Test
    @DisplayName("코드는 그대로 두고 llm.provider 만 바꾸면 다른 제공자가 불린다")
    void providerIsConfiguration() {
        assertThat(gateway("a").generate("test", REQUEST).model()).isEqualTo("a-model");
        assertThat(gateway("b").generate("test", REQUEST).model()).isEqualTo("b-model");
        assertThat(a.calls).isEqualTo(1);
        assertThat(b.calls).isEqualTo(1);
    }

    @Test
    @DisplayName("없는 제공자 이름이면 서버가 뜨지 않는다 — 조용히 꺼지지 않게")
    void unknownProviderFailsAtStartup() {
        assertThatThrownBy(() -> gateway("c")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("c").hasMessageContaining("[a, b]");
    }

    @Test
    @DisplayName("상한에 닿으면 제공자를 부르지 않는다")
    void budgetStopsTheCall() {
        when(budget.tryReserveCall()).thenReturn(false);

        assertThatThrownBy(() -> gateway("a").generate("test", REQUEST)).isInstanceOf(LlmBudgetExceededException.class);

        assertThat(a.calls).isZero();
        assertThat(calls("budget")).isEqualTo(1);
    }

    @Test
    @DisplayName("키가 없으면 상한을 쓰지 않고 거절한다")
    void disabledDoesNotSpendBudget() {
        a.enabled = false;
        assertThatThrownBy(() -> gateway("a").generate("test", REQUEST)).isInstanceOf(LlmRejectedException.class);
        verify(budget, never()).tryReserveCall();
    }

    @Test
    @DisplayName("비용을 상한과 지표에 더한다")
    void recordsCost() {
        gateway("a").generate("test", REQUEST);
        verify(budget).addCost(675); // 1000 × 0.30 + 150 × 2.50
        assertThat(registry.get("shadowfit.llm.cost.usd").tag("provider", "a").counter().count())
                .isCloseTo(0.000675, within(1e-12));
        assertThat(calls("ok")).isEqualTo(1);
    }

    @Test
    @DisplayName("비용을 못 적어도 받은 답은 돌려준다")
    void costFailureKeepsTheAnswer() {
        doThrow(new IllegalStateException("DB")).when(budget).addCost(anyLong());
        assertThat(gateway("a").generate("test", REQUEST).text()).isEqualTo("{}");
    }

    @Test
    @DisplayName("전송 실패는 그대로 올라가고 결말이 남는다")
    void transportErrorPassesThrough() {
        a.failure = new LlmTransportException("503", null);
        assertThatThrownBy(() -> gateway("a").generate("test", REQUEST)).isSameAs(a.failure);
        assertThat(calls("transport-error")).isEqualTo(1);
        verify(budget, never()).addCost(anyLong());
    }

    @Test
    @DisplayName("토큰 수를 못 받았으면 비용은 0, 소수점은 올린다")
    void costRounding() {
        assertThat(LlmClient.microUsd(new LlmResult("", "m", null, null, "STOP"), BigDecimal.ONE, BigDecimal.ONE)).isZero();
        assertThat(LlmClient.microUsd(new LlmResult("", "m", 1, 0, "STOP"), new BigDecimal("0.30"), BigDecimal.ONE)).isEqualTo(1);
    }

    private double calls(String outcome) {
        return registry.get("shadowfit.llm.call").tag("outcome", outcome).counter().count();
    }

    private LlmGateway gateway(String provider) {
        LlmProperties properties = new LlmProperties();
        properties.setProvider(provider);
        return new LlmGateway(List.of(a, b), properties, budget, new LlmMetrics(registry));
    }

    private static final class FakeClient implements LlmClient {
        private final String name;
        private boolean enabled = true;
        private RuntimeException failure;
        private int calls;

        private FakeClient(String name) {
            this.name = name;
        }

        @Override
        public String provider() {
            return name;
        }

        @Override
        public boolean isEnabled() {
            return enabled;
        }

        @Override
        public String model() {
            return name + "-model";
        }

        @Override
        public LlmResult generate(LlmRequest request) {
            calls++;
            if (failure != null) {
                throw failure;
            }
            return new LlmResult("{}", model(), 1000, 150, "STOP");
        }

        @Override
        public long costMicroUsd(LlmResult result) {
            return LlmClient.microUsd(result, new BigDecimal("0.30"), new BigDecimal("2.50"));
        }
    }
}
