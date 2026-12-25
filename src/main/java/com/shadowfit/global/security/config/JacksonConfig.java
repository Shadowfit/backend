package com.shadowfit.global.security.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * 앱 전체가 쓰는 JSON 매퍼 — REST 본문·RestClient·WebSocket 프레임·DB 의 JSON 컬럼이 모두 이 하나를 쓴다.
 *
 * <p>Claude 선택(사용자 미확정, 2026-12-25): Jackson 3 의 새 기본값 대신 <b>Jackson 2 기본값</b>을 유지한다.
 * 새 기본값은 필드 순서(알파벳순)·모르는 필드 허용·날짜 표기·빠진 숫자 필드 처리가 달라, 라이브러리만 바꾸는
 * 변경에서 앱이 받는 JSON 과 400 이 나는 조건이 함께 바뀐다.
 */
@Configuration
public class JacksonConfig {

    /** 스프링 밖(정적 필드·단위 시험)에서도 같은 설정을 쓰게 한다. {@code new ObjectMapper()} 는 Jackson 3 기본값이라 다르다. */
    public static JsonMapper createMapper() {
        return JsonMapper.builderWithJackson2Defaults().build();
    }

    @Bean
    public JsonMapper jsonMapper() {
        return createMapper();
    }
}
