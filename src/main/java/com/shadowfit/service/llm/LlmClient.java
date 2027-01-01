package com.shadowfit.service.llm;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * LLM 제공자 하나 (#1680). 부르는 쪽은 이 인터페이스가 아니라 {@link LlmGateway} 를 쓴다 — 하루 상한과 비용 기록이 거기 있다.
 *
 * <p>제공자를 더할 때: 이 인터페이스를 구현한 빈을 만들고 {@code llm.provider} 를 {@link #provider()} 값으로 바꾼다.
 * 실패는 둘로만 가른다 — 다시 보내면 될 수 있으면 {@link LlmTransportException}, 다시 보내도 같으면 {@link LlmRejectedException}.
 */
public interface LlmClient {

    /** {@code llm.provider} 설정값과 지표 라벨로 쓰는 이름. */
    String provider();

    /** 키가 있어 실제로 부를 수 있나. */
    boolean isEnabled();

    String model();

    LlmResult generate(LlmRequest request);

    /** 이 결과에 든 비용(100만분의 1달러). 토큰 수를 못 받았으면 0. */
    long costMicroUsd(LlmResult result);

    /** 100만 토큰당 달러 = 토큰당 100만분의 1달러라 곱하기만 하면 된다. 적게 잡지 않으려고 올림한다. */
    static long microUsd(LlmResult result, BigDecimal inputUsdPerMillion, BigDecimal outputUsdPerMillion) {
        long input = result.promptTokens() == null ? 0 : result.promptTokens();
        long output = result.outputTokens() == null ? 0 : result.outputTokens();
        return inputUsdPerMillion.multiply(BigDecimal.valueOf(input))
                .add(outputUsdPerMillion.multiply(BigDecimal.valueOf(output)))
                .setScale(0, RoundingMode.CEILING).longValueExact();
    }
}
