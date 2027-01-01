package com.shadowfit.service.llm;

import java.util.Map;

/**
 * @param systemInstruction 역할·금지 사항
 * @param userText          입력. 회원을 가리키는 값(이름·이메일·회원 번호)을 넣지 않는다
 * @param responseSchema    표준 JSON 스키마(소문자 type). 제공자별 꼴로 바꾸는 것은 구현체가 한다
 * @param temperature       낮을수록 같은 입력에 같은 답
 */
public record LlmRequest(String systemInstruction, String userText, Map<String, Object> responseSchema,
                         double temperature) {
}
