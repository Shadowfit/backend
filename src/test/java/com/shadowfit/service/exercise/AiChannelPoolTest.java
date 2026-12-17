package com.shadowfit.service.exercise;

import com.shadowfit.grpc.ExerciseServiceGrpc;
import io.grpc.ClientInterceptor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** AI 채널 풀(#637) — 서비스와 떼어낸 뒤 풀만 따로 본다. 실제 채널은 열지 않는다. */
class AiChannelPoolTest {

    private static final String ADDRESS = "static://ai:8585";

    private static ExerciseServiceGrpc.ExerciseServiceBlockingStub blockingStub() {
        ExerciseServiceGrpc.ExerciseServiceBlockingStub stub = mock(ExerciseServiceGrpc.ExerciseServiceBlockingStub.class);
        when(stub.withInterceptors(any(ClientInterceptor[].class))).thenReturn(stub);
        when(stub.withDeadlineAfter(anyLong(), any())).thenReturn(stub);
        return stub;
    }

    @Test
    @DisplayName("라우팅 키는 워커 수로 나눈 나머지 — 음수 키도 0 이상, 이미 고른 인덱스는 그대로")
    void indexFor() {
        AiChannelPool pool = AiChannelPool.ofStubs(ADDRESS, 3, "t", List.of(), List.of());
        assertThat(pool.indexFor(7)).isEqualTo(1);
        assertThat(pool.indexFor(-1)).isEqualTo(2);
        assertThat(pool.indexFor(pool.indexFor(11))).isEqualTo(pool.indexFor(11));
    }

    @Test
    @DisplayName("세션 워커는 기록된 배정을 따르고, 기록이 없으면 세션 id 해시")
    void workerFor() {
        AiChannelPool pool = AiChannelPool.ofStubs(ADDRESS, 3, "t", List.of(), List.of());
        assertThat(pool.workerFor(4L, "ai:8587")).isEqualTo(2);
        assertThat(pool.workerFor(4L, null)).isEqualTo(1);
    }

    @Test
    @DisplayName("스텁은 고른 워커의 것이고, 인증·cid 인터셉터와 5초 데드라인이 붙는다")
    void stubCarriesInterceptorsAndDeadline() {
        var w0 = blockingStub();
        var w1 = blockingStub();
        AiChannelPool pool = AiChannelPool.ofStubs(ADDRESS, 2, "t", List.of(), List.of(w0, w1));

        assertThat(pool.blockingStub(3)).isSameAs(w1);
        verify(w1).withInterceptors(any(ClientInterceptor[].class));
        verify(w1).withDeadlineAfter(AiChannelPool.CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    @Test
    @DisplayName("워커 수 0 은 설정 오류로 바로 막는다 — 나중에 floorMod 0 으로 터지지 않게")
    void rejectsZeroSize() {
        assertThatThrownBy(() -> AiChannelPool.ofStubs(ADDRESS, 0, "t", List.of(), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("접속 대상 — 기본은 한 호스트의 포트 base+i, 호스트에 {i} 가 있으면 워커마다 다른 호스트·같은 포트")
    void workerTargets() {
        assertThat(AiChannelPool.workerTargets("static://shadowfit-ai:8585", 3))
                .containsExactly("shadowfit-ai:8585", "shadowfit-ai:8586", "shadowfit-ai:8587");
        assertThat(AiChannelPool.workerTargets("static://shadowfit-ai-{i}.shadowfit-ai:8585", 2))
                .containsExactly("shadowfit-ai-0.shadowfit-ai:8585", "shadowfit-ai-1.shadowfit-ai:8585");
    }
}
