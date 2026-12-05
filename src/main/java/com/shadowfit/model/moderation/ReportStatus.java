package com.shadowfit.model.moderation;

/** 신고 처리 상태. 관리자가 대상 단위로 처리하면 그 대상의 {@link #OPEN} 신고가 한꺼번에 바뀐다. */
public enum ReportStatus {
    /** 검토 전. 자동 숨김 판정은 이 상태의 신고자 수로 센다. */
    OPEN,
    /** 관리자가 조치했다(삭제·정지). */
    ACTIONED,
    /** 관리자가 문제없다고 봤다(복구·기각). 기각된 신고는 다음 자동 숨김 판정에 안 센다. */
    DISMISSED
}
