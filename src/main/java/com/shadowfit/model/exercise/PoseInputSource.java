package com.shadowfit.model.exercise;

/**
 * 운동 세션의 입력 방식 (2026-12-17). 앱이 세션을 만들 때 밝히고, Spring 은 AI 의 StartAnalysis 로 그대로 넘긴다
 * (proto {@code AnalyzeRequest.input_source}). 저장하지 않는다. 사진 방식과 AI 의 검출기 자리가
 * 2026-12-20 에 없어져, 지금은 AI 가 로그에만 남긴다.
 *
 * <ul>
 *   <li>{@link #DEVICE}: 폰이 관절을 찾아 좌표를 보낸다(POST /pose/frames). 지금 앱은 늘 이 값이다.</li>
 *   <li>{@link #SERVER}: 사진을 보내던 방식(POST /pose, 2026-12-20 삭제). 구버전 앱의 요청이 400 이 되지 않게 이름만 남겨 둔다.</li>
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
