package com.shadowfit.model.exercise;

/** 회차가 빠질 수 있는 구간(#1454). {@code UNKNOWN} 은 빠진 것은 맞지만 어느 쪽인지 모르는 회차다. */
public enum DeliveryStage {
    PHONE_TO_AI, AI_TO_BACKEND, BACKEND_TO_DB, UNKNOWN
}
