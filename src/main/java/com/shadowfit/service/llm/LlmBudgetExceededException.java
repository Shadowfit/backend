package com.shadowfit.service.llm;

/** 오늘 호출 수나 비용이 상한에 닿아 부르지 않았다. 내일까지는 다시 보내도 같다 — 부르는 쪽이 LLM 없는 답으로 내려간다. */
public class LlmBudgetExceededException extends RuntimeException {
    public LlmBudgetExceededException(String message) {
        super(message);
    }
}
