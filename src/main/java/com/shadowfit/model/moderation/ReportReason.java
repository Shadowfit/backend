package com.shadowfit.model.moderation;

/** 신고 사유. 앱의 신고 시트가 이 여섯 개를 보여 준다. 이름이 그대로 저장된다 — 바꾸면 기존 행을 못 읽는다. */
public enum ReportReason {
    SPAM, ABUSE, SEXUAL, HATE, PRIVACY, OTHER
}
