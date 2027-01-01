package com.shadowfit.model.appevent;

import java.util.Set;

/**
 * 앱이 보낼 수 있는 이벤트. {@code api/app-events.json} 과 같아야 한다({@code AppEventContractTest}).
 * 목록에 없는 이름이나 값은 저장하지 않는다.
 */
public enum AppEventName {

    EXERCISE_OPENED(ValueKind.NUMBER),
    CAMERA_PERMISSION_ASKED(ValueKind.NONE),
    CAMERA_PERMISSION_RESULT("granted", "denied", "blocked"),
    DEVICE_UNSUPPORTED("no_module", "model_failed", "too_slow"),
    START_PRESSED(ValueKind.NUMBER),
    HEALTH_NOTICE_RESULT("accepted", "cancelled"),
    CAMERA_CHECK_RESULT("passed", "skipped", "cancelled"),
    SESSION_START_FAILED("offline", "server_error", "config"),
    SESSION_STARTED(ValueKind.NUMBER);

    /** 위치 확인의 마지막 안내. 앱의 {@code CameraCheckStatus} 와 같다. */
    public static final Set<String> CAMERA_GUIDES = Set.of("WAITING", "NO_PERSON", "OUT_OF_FRAME", "UNCLEAR", "NOT_PLANK", "FRONT", "OK");

    public enum ValueKind { NONE, NUMBER, CHOICE }

    private final ValueKind kind;
    private final Set<String> choices;

    AppEventName(ValueKind kind) {
        this.kind = kind;
        this.choices = Set.of();
    }

    AppEventName(String... choices) {
        this.kind = ValueKind.CHOICE;
        this.choices = Set.of(choices);
    }

    /** 앱과 주고받는 이름이자 DB 에 저장하는 이름. */
    public String wireName() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }

    public ValueKind kind() {
        return kind;
    }

    public Set<String> choices() {
        return choices;
    }

    /** 이 이벤트에 붙을 수 있는 detail. 비어 있으면 받지 않는다. */
    public Set<String> details() {
        return this == CAMERA_CHECK_RESULT ? CAMERA_GUIDES : Set.of();
    }

    public static AppEventName fromWire(String name) {
        for (AppEventName n : values()) {
            if (n.wireName().equals(name)) {
                return n;
            }
        }
        return null;
    }
}
