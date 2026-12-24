package com.shadowfit.model.moderation;

/** 관리자 조치 종류 — {@code moderation_actions.action}. SUSPEND·UNSUSPEND 의 대상은 늘 MEMBER 다. */
public enum ModerationActionType {
    REMOVE_CONTENT,
    RESTORE_CONTENT,
    DISMISS_REPORT,
    SUSPEND,
    UNSUSPEND
}
