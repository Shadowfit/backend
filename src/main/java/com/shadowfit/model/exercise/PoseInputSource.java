package com.shadowfit.model.exercise;

/**
 * 운동 세션의 입력 방식 (2026-12-17). 앱이 세션을 만들 때 밝히고, Spring 은 AI 의 StartAnalysis 로 그대로 넘긴다
 * (proto {@code AnalyzeRequest.input_source}). 저장하지 않는다 — AI 가 첫 프레임으로 다시 고정하므로 이 값은
 * «시작할 때 검출기 자리를 잡을지» 만 정한다.
 *
 * <ul>
 *   <li>{@link #DEVICE}: 폰이 관절을 찾아 좌표를 보낸다(POST /pose/frames). AI 는 검출기 풀 자리를 잡지 않는다.</li>
 *   <li>{@link #SERVER}: 사진을 보낸다(POST /pose). 생략한 구버전 앱과 같다.</li>
 * </ul>
 */
public enum PoseInputSource {
    DEVICE("device"),
    SERVER("server");

    private final String wire;

    PoseInputSource(String wire) {
        this.wire = wire;
    }

    /** proto 로 보내는 값. */
    public String wire() {
        return wire;
    }
}
