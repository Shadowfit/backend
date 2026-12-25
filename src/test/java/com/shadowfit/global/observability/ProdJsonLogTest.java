package com.shadowfit.global.observability;

import com.shadowfit.global.security.config.JacksonConfig;
import tools.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

/** logback-spring.xml — 운영만 한 줄 JSON. CloudWatch 필터(infra/terraform/visibility.tf)가 이 필드 이름에 기댄다. */
@DisplayName("운영 로그 JSON 형식")
@ExtendWith(OutputCaptureExtension.class)
class ProdJsonLogTest {

    @Configuration
    static class Empty {
    }

    @Test
    @DisplayName("prod 는 한 줄 JSON 에 level·MDC·예외가 필드로, 그 밖은 글자 형식 그대로")
    void jsonOnlyInProd(CapturedOutput output) throws Exception {
        try {
            logWith("prod", "json-marker");
        } finally {
            // 로그 설정은 JVM 전체에 걸린다 — 프로파일 없이 다시 띄워 뒤의 시험을 원래 형식으로 되돌린다.
            logWith("test", "text-marker");
        }

        String json = lineWith(output, "json-marker");
        JsonNode node = JacksonConfig.createMapper().readTree(json);
        assertThat(node.path("level").asString()).isEqualTo("ERROR");
        assertThat(node.path("cid").asString()).isEqualTo("cid-1");
        assertThat(node.path("actor").asString()).isEqualTo("7");
        assertThat(node.path("logger_name").asString()).isEqualTo(getClass().getName());
        assertThat(node.path("stack_trace").asString()).contains("IllegalStateException: boom");

        assertThat(lineWith(output, "text-marker")).contains("[cid-1|·|7]").doesNotStartWith("{");
    }

    private void logWith(String profile, String marker) {
        // 다른 시험의 컨텍스트가 떠 있으면 Boot 는 «이미 초기화됨» 으로 보고 logback 설정을 다시 읽지 않는다.
        LoggingSystem.get(getClass().getClassLoader()).cleanUp();
        try (ConfigurableApplicationContext ignored = new SpringApplicationBuilder(Empty.class)
                .web(WebApplicationType.NONE).profiles(profile).run()) {
            MDC.put("cid", "cid-1");
            MDC.put("actor", "7");
            LoggerFactory.getLogger(getClass()).error(marker, new IllegalStateException("boom"));
        } finally {
            MDC.clear();
        }
    }

    private static String lineWith(CapturedOutput output, String marker) {
        return output.getAll().lines().filter(l -> l.contains(marker)).findFirst().orElseThrow();
    }
}
