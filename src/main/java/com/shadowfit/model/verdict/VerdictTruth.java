package com.shadowfit.model.verdict;

/** 관리자가 확인한 정답. 이 값이 있어야 라벨로 내보낸다. */
public enum VerdictTruth {
    /** 한 회가 맞고 자세가 좋았다. */
    GOOD,
    /** 한 회가 맞고 자세가 나빴다. */
    BAD,
    /** 한 회가 아니다. */
    NOT_A_REP,
    /** 남은 기록만으로는 알 수 없다. 라벨로 내보내지 않는다. */
    UNKNOWN
}
