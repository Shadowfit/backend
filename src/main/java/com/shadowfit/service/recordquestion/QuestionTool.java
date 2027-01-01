package com.shadowfit.service.recordquestion;

/** 모델이 고를 수 있는 것 전부 — 조회 세 가지와 답하지 않는 이유 세 가지. */
public enum QuestionTool {
    /** 운동한 날·횟수·평균 싱크로율. */
    TOTALS(null),
    /** 바로 앞 기간과 비교. */
    COMPARE(null),
    /** 싱크로율이 자주 가장 낮았던 회차. */
    WEAK_REP(null),
    HEALTH("통증이나 부상, 몸 상태에 대해서는 답할 수 없어요. 아프면 운동을 멈추고 전문가와 상의해 주세요."),
    OTHER_PERSON("내 운동 기록만 답할 수 있어요."),
    UNSUPPORTED("아직 답할 수 없는 질문이에요. 운동한 날과 횟수, 평균 싱크로율, 지난 기간과의 비교, 자주 흔들리는 회차를 물어볼 수 있어요.");

    /** 답하지 않을 때 보여 줄 문장. 조회면 null. */
    final String refusal;

    QuestionTool(String refusal) {
        this.refusal = refusal;
    }
}
