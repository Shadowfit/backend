package com.shadowfit.service.exercise;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 세션 ↔ AI 워커 배정 값 계산(ai-sticky-routing.md §5-2 ㄴ). 순수 함수라 스프링 없이 돈다.
 * 핵심 계약은 둘 — ① 배정 정책은 예전 해시({@code sessionId % N})와 같은 값이다(배치가 안 바뀐다),
 * ② 기록이 있으면 N 이 바뀌어도 기록을 따른다(진행 중 세션이 안 옮겨 간다).
 */
@DisplayName("AiWorkerEndpoints")
class AiWorkerEndpointsTest {

    private static final String ADDR = "static://shadowfit-ai:8585";

    @Test
    @DisplayName("엔드포인트는 host:(basePort+index) 다 — 채널 인덱스 i 와 포트 base+i 의 짝")
    void endpointOf_pairsIndexWithPort() {
        assertThat(AiWorkerEndpoints.endpointOf(ADDR, 0)).isEqualTo("shadowfit-ai:8585");
        assertThat(AiWorkerEndpoints.endpointOf(ADDR, 2)).isEqualTo("shadowfit-ai:8587");
        assertThat(AiWorkerEndpoints.endpointOf("shadowfit-ai:8585", 1)).as("static:// 없이도").isEqualTo("shadowfit-ai:8586");
    }

    @Test
    @DisplayName("주소가 비었거나 이상하면 null — 기록하지 않는 쪽으로 안전하게 떨어진다")
    void endpointOf_unusableAddress_isNull() {
        assertThat(AiWorkerEndpoints.endpointOf(null, 0)).isNull();
        assertThat(AiWorkerEndpoints.endpointOf("  ", 0)).isNull();
        assertThat(AiWorkerEndpoints.endpointOf("static://no-port", 0)).isNull();
        assertThat(AiWorkerEndpoints.endpointOf("static://host:abc", 0)).isNull();
    }

    @Test
    @DisplayName("배정 정책은 해시 — sessionId % N 번째 워커 (예전에 매번 계산하던 값과 같다)")
    void assign_isHashOfSessionId() {
        assertThat(AiWorkerEndpoints.assign(ADDR, 3, 7L)).isEqualTo("shadowfit-ai:8586");  // 7 % 3 = 1
        assertThat(AiWorkerEndpoints.assign(ADDR, 3, 9L)).isEqualTo("shadowfit-ai:8585");  // 9 % 3 = 0
        assertThat(AiWorkerEndpoints.assign(ADDR, 0, 9L)).as("풀 크기 0 → 기록 안 함").isNull();
        assertThat(AiWorkerEndpoints.assign(null, 3, 9L)).isNull();
    }

    @Test
    @DisplayName("기록이 없으면(기록 도입 전 세션) 예전과 같은 해시 인덱스")
    void indexOf_withoutRecord_fallsBackToHash() {
        assertThat(AiWorkerEndpoints.indexOf(ADDR, 3, 7L, null)).isEqualTo(1);
        assertThat(AiWorkerEndpoints.indexOf(ADDR, 3, 7L, " ")).isEqualTo(1);
        assertThat(AiWorkerEndpoints.indexOf(null, 3, 7L, "shadowfit-ai:8587")).as("주소 설정 없음").isEqualTo(1);
    }

    @Test
    @DisplayName("기록이 있으면 해시가 아니라 기록을 따른다")
    void indexOf_withRecord_followsRecord() {
        // 7 % 3 = 1 이지만 기록은 8587(= 인덱스 2)
        assertThat(AiWorkerEndpoints.indexOf(ADDR, 3, 7L, "shadowfit-ai:8587")).isEqualTo(2);
    }

    @Test
    @DisplayName("워커 수가 바뀌어도 진행 중 세션은 시작 때 붙은 워커에 그대로 붙어 있다 — 기록의 존재 이유")
    void indexOf_survivesPoolResize() {
        long sessionId = 10L;
        String recorded = AiWorkerEndpoints.assign(ADDR, 3, sessionId);   // 10 % 3 = 1 → 8586
        assertThat(recorded).isEqualTo("shadowfit-ai:8586");

        // 해시만 쓰던 때: 풀이 4개로 늘면 10 % 4 = 2 → 다른 워커로 가서 세션을 못 찾는다
        assertThat(Math.floorMod(sessionId, 4)).isEqualTo(2);
        // 기록을 읽으면: 풀이 4개가 돼도 1번 그대로
        assertThat(AiWorkerEndpoints.indexOf(ADDR, 4, sessionId, recorded)).isEqualTo(1);
    }

    @Test
    @DisplayName("기록된 엔드포인트가 현재 풀에 없으면 해시로 대체한다 (경고 로그와 함께)")
    void indexOf_recordNotInPool_fallsBackToHash() {
        // 풀이 2개로 줄어 8587 이 사라짐 — 7 % 2 = 1
        assertThat(AiWorkerEndpoints.indexOf(ADDR, 2, 7L, "shadowfit-ai:8587")).isEqualTo(1);
        // 호스트가 바뀐 경우도 같다
        assertThat(AiWorkerEndpoints.indexOf(ADDR, 3, 7L, "other-host:8586")).isEqualTo(1);
    }
}
