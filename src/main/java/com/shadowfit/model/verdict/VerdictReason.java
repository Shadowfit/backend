package com.shadowfit.model.verdict;

/**
 * 회원이 고르는 «판정이 틀린 이유». 자유 입력은 받지 않는다 — 고른 이유만으로 라벨을 만들 수 있고, 글에는 개인정보가 섞일 수 있다.
 * 항목은 Claude 선택(사용자 미확정).
 */
public enum VerdictReason {
    /** 자세가 괜찮았는데 점수가 낮다. */
    SCORE_TOO_LOW(true),
    /** 자세가 나빴는데 점수가 높거나 알려 주지 않았다. */
    SCORE_TOO_HIGH(true),
    /** 하지 않은 실수를 지적했다. */
    WRONG_FEEDBACK(true),
    /** 한 회가 아닌데 세었다. */
    NOT_A_REP(true),
    /** 한 회를 했는데 세지 않았다. */
    SHOULD_COUNT(false);

    private final boolean counted;

    VerdictReason(boolean counted) {
        this.counted = counted;
    }

    /** 인정 회차에 고르는 이유면 true, 미인정 시도에 고르는 이유면 false. */
    public boolean isForCounted() {
        return counted;
    }
}
