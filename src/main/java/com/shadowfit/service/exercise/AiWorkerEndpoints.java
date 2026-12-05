package com.shadowfit.service.exercise;

import lombok.extern.slf4j.Slf4j;

/**
 * 세션 ↔ AI 워커 배정의 «값» 을 다루는 순수 함수 모음 (docs/decisions/ai-sticky-routing.md §5-2 ㄴ).
 *
 * <p>배정 정책은 <b>해시</b>({@code sessionId % 풀크기}, §10-6 ② 추천)다 — 이 변경 전까지 매 호출마다
 * 계산하던 값과 <b>똑같다</b>. 달라진 건 그 결과를 {@code exercise_sessions.ai_instance_endpoint}
 * 에 <b>기록</b>하고, 이후 호출은 계산이 아니라 기록을 읽는다는 점이다. 그래서 워커 수(N)가 바뀌어도
 * 진행 중 세션은 시작 때 붙은 워커에 그대로 붙어 있다(해시는 N 이 바뀌면 같은 세션이 다른 워커로 간다).
 *
 * <p>기록하는 값은 워커 인덱스가 아니라 <b>gRPC 엔드포인트({@code host:port})</b>다. 인덱스는
 * 「풀의 몇 번째인가」라 풀 순서·크기가 바뀌면 뜻이 달라지지만, 엔드포인트는 그 자체로 대상을 가리킨다.
 * 폰으로 나가는 값(응답의 {@code aiWorkerIndex}, {@code X-AI-Worker} 헤더)은 이 엔드포인트를 현재 풀에서
 * 찾아 되돌린 인덱스라 프론트·nginx 계약은 그대로다.
 *
 * <p>채널 인덱스 i 는 gRPC 포트 {@code basePort + i} 와 짝이다 ({@code ExerciseAnalysisService.initAiChannelPool}
 * 의 규칙과 같다).
 */
@Slf4j
final class AiWorkerEndpoints {

    private static final String STATIC_PREFIX = "static://";

    private AiWorkerEndpoints() {
    }

    /** 인덱스 {@code index} 워커의 gRPC 엔드포인트. 주소 설정이 없으면(테스트 등) {@code null}. */
    static String endpointOf(String address, int index) {
        HostPort hp = parse(address);
        return hp == null ? null : hp.host() + ":" + (hp.basePort() + index);
    }

    /**
     * 새 세션을 붙일 워커의 엔드포인트 — 정책은 해시다. 주소 설정이 없거나 풀 크기가 0 이하면
     * {@code null} 을 돌려 «기록하지 않는다» 로 둔다(읽는 쪽이 그때는 해시로 되돌아간다).
     */
    static String assign(String address, int poolSize, long sessionId) {
        if (poolSize <= 0) {
            return null;
        }
        return endpointOf(address, Math.floorMod(sessionId, poolSize));
    }

    /**
     * 이 세션이 붙어 있는 워커 인덱스.
     *
     * <ul>
     *   <li>기록이 있고 현재 풀에 있으면 → 그 인덱스</li>
     *   <li>기록이 없으면(이 기능 배포 전 세션) → 해시. 예전과 같은 값이다</li>
     *   <li>기록이 있는데 현재 풀에 없으면(풀이 줄었거나 호스트가 바뀜) → 해시로 되돌리되 <b>경고</b>를 남긴다.
     *       조용히 다른 워커로 보내면 «세션 없음» 으로 반려되므로 눈에 띄어야 한다</li>
     * </ul>
     */
    static int indexOf(String address, int poolSize, long sessionId, String recordedEndpoint) {
        int hashed = Math.floorMod(sessionId, Math.max(poolSize, 1));
        if (recordedEndpoint == null || recordedEndpoint.isBlank() || parse(address) == null) {
            return hashed;
        }
        for (int i = 0; i < poolSize; i++) {
            if (recordedEndpoint.equals(endpointOf(address, i))) {
                return i;
            }
        }
        log.warn("세션 {} 의 기록된 AI 엔드포인트 '{}' 가 현재 풀(크기 {})에 없다 — 해시({})로 대체",
                sessionId, recordedEndpoint, poolSize, hashed);
        return hashed;
    }

    private static HostPort parse(String address) {
        if (address == null || address.isBlank()) {
            return null;
        }
        String hostPort = address.startsWith(STATIC_PREFIX) ? address.substring(STATIC_PREFIX.length()) : address;
        int colon = hostPort.lastIndexOf(':');
        if (colon <= 0) {
            return null;
        }
        try {
            return new HostPort(hostPort.substring(0, colon), Integer.parseInt(hostPort.substring(colon + 1)));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private record HostPort(String host, int basePort) {
    }
}
