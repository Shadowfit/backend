package com.shadowfit.service.llm;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/** {@code llm.gemini.*} — 값의 근거는 application.yml 주석. */
@Component
@ConfigurationProperties(prefix = "llm.gemini")
@Getter
@Setter
public class GeminiProperties {

    /** 비어 있으면 LLM 을 안 부른다 — 조회는 행을 만들지 않고 TEMPLATE_FALLBACK 으로 답한다. 이미 예약된 행은 reason=disabled 로 닫힌다. */
    private String apiKey = "";

    private String baseUrl = "https://generativelanguage.googleapis.com/v1beta";

    /** 모델명은 설정값이다 — 2026-09-14 실측에서 2.5-flash-lite 가 404 로 사라져 있었다. */
    private String model = "gemini-3.5-flash-lite";

    private int timeoutSeconds = 10;

    /** 100만 토큰당 달러 — 모델을 바꾸면 같이 바꾼다. 비용 지표와 하루 상한이 이 값으로 계산된다. */
    private BigDecimal inputUsdPerMillion = new BigDecimal("0.30");

    private BigDecimal outputUsdPerMillion = new BigDecimal("2.50");

    public boolean isEnabled() {
        return apiKey != null && !apiKey.isBlank();
    }
}
