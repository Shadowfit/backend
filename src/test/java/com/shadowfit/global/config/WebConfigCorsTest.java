package com.shadowfit.global.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** CORS 허용 출처 규칙 (보안 점검 2026-12-02). 운영에서 설정 누락이 «전부 허용» 이나 «조용히 깨짐» 으로 새면 안 된다. */
class WebConfigCorsTest {

    private static MockEnvironment prod() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");
        return env;
    }

    @Test
    @DisplayName("쉼표로 구분된 값을 다듬어 읽는다 — 빈 칸·빈 항목은 버린다")
    void parsesCommaSeparated() {
        assertThat(WebConfig.parse(" https://a.example , ,https://b.example "))
                .containsExactly("https://a.example", "https://b.example");
        assertThat(WebConfig.parse("")).isEmpty();
        assertThat(WebConfig.parse(null)).isEmpty();
    }

    @Test
    @DisplayName("🔴 prod 에서 비어 있으면 기동을 막는다")
    void prodRejectsEmpty() {
        assertThatThrownBy(() -> new WebConfig("", prod()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CORS_ALLOWED_ORIGINS");
    }

    @Test
    @DisplayName("🔴 prod 에서 와일드카드는 기동을 막는다 — 패턴 안의 * 도")
    void prodRejectsWildcard() {
        assertThatThrownBy(() -> new WebConfig("*", prod())).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new WebConfig("https://*.example.com", prod())).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("prod 에서 명시한 주소는 통과한다")
    void prodAcceptsExplicit() {
        assertThatCode(() -> new WebConfig("https://admin.example.com", prod())).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("prod 가 아니면 비어 있거나 * 여도 기동한다 — base 는 불허, dev 는 편의")
    void nonProdIsLenient() {
        assertThatCode(() -> new WebConfig("", new MockEnvironment())).doesNotThrowAnyException();
        assertThatCode(() -> new WebConfig("*", new MockEnvironment())).doesNotThrowAnyException();
    }
}
