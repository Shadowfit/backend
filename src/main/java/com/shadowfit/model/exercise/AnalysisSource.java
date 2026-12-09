package com.shadowfit.model.exercise;

/**
 * 세션의 프레임 입력 방식(V43) — AI 의 완료 통보({@code SessionCompleteRequest.analysis_source})에서 온다.
 *
 * <p>«모름» 은 이 enum 에 없다 — 저장하지 않고 컬럼을 {@code NULL} 로 둔다(이 컬럼이 생기기 전 세션, 구버전 AI, 프레임이 안 온 세션).
 * {@code @Enumerated(EnumType.STRING)} 이라 상수 이름이 그대로 저장된다 — 이름을 바꾸면 기존 행을 못 읽는다.
 * 온디바이스 설계: docs/decisions/on-device-landmarks-input-design.md §5·§6.
 */
public enum AnalysisSource {
    /** 사진 입력 — 서버가 관절을 찾았다(POST /pose). */
    SERVER,
    /** 좌표 입력 — 폰이 관절을 찾았다(POST /pose/frames). */
    DEVICE;

    /** proto 값 → 저장할 값. 모름(UNSPECIFIED)·모르는 값(UNRECOGNIZED)은 {@code null} 이다 — 억지로 어느 쪽에 넣지 않는다. */
    public static AnalysisSource fromProto(com.shadowfit.grpc.AnalysisSource proto) {
        return switch (proto) {
            case ANALYSIS_SOURCE_SERVER -> SERVER;
            case ANALYSIS_SOURCE_DEVICE -> DEVICE;
            case ANALYSIS_SOURCE_UNSPECIFIED, UNRECOGNIZED -> null;
        };
    }
}
