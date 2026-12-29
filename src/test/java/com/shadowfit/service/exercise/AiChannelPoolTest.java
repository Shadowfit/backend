package com.shadowfit.service.exercise;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/** AI 워커 풀(#637) — 서비스와 떼어낸 뒤 풀만 따로 본다. 실제 호출은 {@code HttpAiStubTest} 가 본다. */
class AiChannelPoolTest {

    private static final String ADDRESS = "shadowfit-ai:8000";

    @Test
    @DisplayName("라우팅 키는 워커 수로 나눈 나머지 — 음수 키도 0 이상, 이미 고른 인덱스는 그대로")
    void indexFor() {
        AiChannelPool pool = AiChannelPool.ofStubs(ADDRESS, 3, List.of());
        assertThat(pool.indexFor(7)).isEqualTo(1);
        assertThat(pool.indexFor(-1)).isEqualTo(2);
        assertThat(pool.indexFor(pool.indexFor(11))).isEqualTo(pool.indexFor(11));
    }

    @Test
    @DisplayName("세션 워커는 기록된 배정을 따르고, 기록이 없으면 세션 id 해시")
    void workerFor() {
        AiChannelPool pool = AiChannelPool.ofStubs(ADDRESS, 3, List.of());
        assertThat(pool.workerFor(4L, "shadowfit-ai:8002")).isEqualTo(2);
        assertThat(pool.workerFor(4L, null)).isEqualTo(1);
    }

    @Test
    @DisplayName("스텁은 고른 워커의 것이다")
    void stubOfWorker() {
        AiStub w0 = mock(AiStub.class);
        AiStub w1 = mock(AiStub.class);
        AiChannelPool pool = AiChannelPool.ofStubs(ADDRESS, 2, List.of(w0, w1));

        assertThat(pool.stub(3)).isSameAs(w1);
    }

    @Test
    @DisplayName("워커 수 0 은 설정 오류로 바로 막는다 — 나중에 floorMod 0 으로 터지지 않게")
    void rejectsZeroSize() {
        assertThatThrownBy(() -> AiChannelPool.ofStubs(ADDRESS, 0, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
