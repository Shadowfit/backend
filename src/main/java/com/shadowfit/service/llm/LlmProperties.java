package com.shadowfit.service.llm;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** {@code llm.*} 중 제공자와 상관없는 것 — 값의 근거는 application.yml 주석. */
@Component
@ConfigurationProperties(prefix = "llm")
@Getter
@Setter
public class LlmProperties {

    /** {@link LlmClient#provider()} 중 하나. 없는 이름이면 서버가 뜨지 않는다. */
    private String provider = GeminiClient.PROVIDER;

    private Budget budget = new Budget();

    @Getter
    @Setter
    public static class Budget {
        private int dailyCalls = 500;
        private long dailyCostMicroUsd = 1_000_000;
    }
}
