package com.shadowfit.service.llm;

/** LLM 호출 한 번의 결과 — 본문 텍스트(JSON 문자열)와 «누가 썼나·얼마 썼나». */
public record LlmResult(String text, String model, Integer promptTokens, Integer outputTokens, String finishReason) {
}
