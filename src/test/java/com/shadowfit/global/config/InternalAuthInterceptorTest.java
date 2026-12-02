package com.shadowfit.global.config;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class InternalAuthInterceptorTest {

    @Test
    void 같은_토큰이면_통과한다() {
        assertThat(InternalAuthInterceptor.matches("Bearer secret-123", "secret-123")).isTrue();
    }

    @Test
    void 다르거나_없는_헤더는_막는다() {
        assertThat(InternalAuthInterceptor.matches("Bearer secret-124", "secret-123")).isFalse();
        assertThat(InternalAuthInterceptor.matches("Bearer secret-12", "secret-123")).isFalse();
        assertThat(InternalAuthInterceptor.matches("secret-123", "secret-123")).isFalse();
        assertThat(InternalAuthInterceptor.matches(null, "secret-123")).isFalse();
    }

    @Test
    void 서버_토큰이_비어_있으면_빈_Bearer_로_열리지_않는다() {
        assertThat(InternalAuthInterceptor.matches("Bearer ", "")).isFalse();
        assertThat(InternalAuthInterceptor.matches("Bearer null", null)).isFalse();
    }
}
