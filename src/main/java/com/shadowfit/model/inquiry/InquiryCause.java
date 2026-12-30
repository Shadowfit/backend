package com.shadowfit.model.inquiry;

/** 관리자가 답할 때 고르는 원인(#1472). 회원이 고르는 {@link InquiryCategory} 와 다르다 — 회원은 무엇이 원인인지 모른다. */
public enum InquiryCause {
    USAGE, BUG, REQUEST, ACCOUNT, UNKNOWN
}
