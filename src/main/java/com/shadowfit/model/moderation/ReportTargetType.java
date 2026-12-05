package com.shadowfit.model.moderation;

/** 신고 대상의 종류(문서 40 R1). 모임 이름·설명은 따로 없다 — 모임장을 {@link #MEMBER} 로 신고한다. */
public enum ReportTargetType {
    /** 피드 글 — {@code group_events.id}. 공유 글(사진·캡션)이 주 대상이지만 작성자가 있는 글이면 다 된다. */
    FEED_POST,
    /** 응원 한마디 — {@code event_cheers.id}. */
    CHEER,
    /** 사용자(닉네임·프로필 사진, 모임장이면 모임 이름·설명) — {@code users.id}. 자동 숨김 없이 관리자 검토만. */
    MEMBER
}
