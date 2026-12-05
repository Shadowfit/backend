package com.shadowfit.model.moderation;

/** 관리자 조치 종류 — {@code moderation_actions.action}. 정지·해제는 ③(SUSPEND·UNSUSPEND)에서 더한다. */
public enum ModerationActionType {
    REMOVE_CONTENT,
    RESTORE_CONTENT,
    DISMISS_REPORT
}
