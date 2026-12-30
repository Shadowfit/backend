package com.shadowfit.model.appevent;

/**
 * 운동 화면을 연 뒤 어디까지 갔나. <b>선언 순서가 곧 앞뒤</b>다. 한 번 연 것({@code attempt_id})은 가장 멀리 간 단계 하나로만 센다.
 */
public enum AppFunnelStage {

    /** 화면만 열고 아무것도 누르지 않았다. */
    OPENED,
    /** 카메라 권한을 묻는 창에서 멈췄거나 거절했다. */
    PERMISSION_STOPPED,
    /** 권한을 허용하고 시작은 누르지 않았다. */
    PERMISSION_GRANTED,
    DEVICE_UNSUPPORTED,
    /** 시작을 눌렀지만 그 뒤로 남은 것이 없다. */
    START_PRESSED,
    HEALTH_NOTICE_CANCELLED,
    CAMERA_CHECK_CANCELLED,
    /** 위치 확인을 통과하거나 건너뛰었지만 세션이 시작되지 않았다. */
    CAMERA_CHECK_DONE,
    SESSION_START_FAILED,
    /** 세션은 시작했지만 한 회도 세지 못했다. */
    SESSION_STARTED,
    FIRST_REP
}
