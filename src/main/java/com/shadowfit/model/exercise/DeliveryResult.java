package com.shadowfit.model.exercise;

/** 단계별 숫자를 맞춰 본 결과(#1454). {@code UNKNOWN} 은 한 구간이라도 비교할 숫자가 없었고, 비교한 구간에서는 빠진 것이 없었다는 뜻이다. */
public enum DeliveryResult {
    OK, LOST, UNKNOWN
}
