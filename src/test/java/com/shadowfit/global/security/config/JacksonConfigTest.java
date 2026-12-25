package com.shadowfit.global.security.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 매퍼가 Jackson 3 의 새 기본값으로 바뀌면 앱이 받는 JSON 이 조용히 달라진다 — 그 경계를 고정한다. */
@DisplayName("JacksonConfig — Jackson 2 기본 동작 유지")
class JacksonConfigTest {

    private final JsonMapper mapper = JacksonConfig.createMapper();

    record Sample(String zeta, int alpha) {
    }

    @Test
    @DisplayName("필드는 알파벳순이 아니라 선언 순서로 나간다")
    void keepsDeclarationOrder() {
        assertThat(mapper.writeValueAsString(new Sample("z", 1))).isEqualTo("{\"zeta\":\"z\",\"alpha\":1}");
    }

    @Test
    @DisplayName("모르는 필드는 거절하고, 숫자 필드의 null 은 0 으로 받는다")
    void keepsReadRules() {
        assertThatThrownBy(() -> mapper.readValue("{\"zeta\":\"z\",\"alpha\":1,\"other\":1}", Sample.class))
                .isInstanceOf(JacksonException.class);
        assertThat(mapper.readValue("{\"zeta\":\"z\",\"alpha\":null}", Sample.class).alpha()).isZero();
    }

    @Test
    @DisplayName("글자 자리에 객체가 와도 asString(기본값) 은 예외를 던지지 않는다")
    void asStringWithDefaultDoesNotThrowOnObject() {
        assertThat(mapper.readTree("{\"username\":{}}").get("username").asString("")).isEmpty();
    }
}
