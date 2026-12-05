package com.shadowfit.model.moderation;

/**
 * 글·응원의 검수 상태({@code moderation_status}). {@code null} 이 정상이다 — 컬럼이 생기기 전 행과 같은 값이라
 * 기존 데이터를 건드리지 않는다. 둘 다 모두에게서 숨긴다.
 */
public enum ModerationStatus {
    /** 서로 다른 신고자가 기준(기본 3명) 이상 — 자동으로 숨기고 관리자 검토를 기다린다. */
    HIDDEN,
    /** 관리자가 지웠다. 행은 남긴다(복구 가능). */
    REMOVED
}
