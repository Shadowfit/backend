package com.shadowfit.service.coaching;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.LifecycleAutoConfiguration;
import org.springframework.boot.http.converter.autoconfigure.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 스트림이 열린 채 서버를 내리면 종료 대기를 다 쓰지 않고 바로 끝나는가 — 진짜 Tomcat 으로 본다.
 *
 * <p>MockMvc 에는 웹 서버가 없어 graceful shutdown 이 안 돈다. DB·보안은 이 질문과 무관해 뺀 최소 구성이다.
 */
@DisplayName("트레이너 SSE 와 서버 종료")
class TrainerStreamShutdownTest {

    /** 스트림을 안 닫으면 종료가 이만큼 걸린다. */
    private static final Duration SHUTDOWN_WAIT = Duration.ofSeconds(10);

    @Test
    @DisplayName("열린 스트림이 있어도 종료 대기 시간을 다 쓰지 않는다")
    void openStream_doesNotHoldShutdown() throws Exception {
        ConfigurableApplicationContext context = new SpringApplicationBuilder(TestApp.class).run(
                "--spring.config.location=optional:classpath:/none/",
                "--server.port=0",
                "--server.shutdown=graceful",
                "--spring.lifecycle.timeout-per-shutdown-phase=" + SHUTDOWN_WAIT.toSeconds() + "s");
        try {
            String port = context.getEnvironment().getProperty("local.server.port");
            HttpResponse<java.io.InputStream> response = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/stream")).build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            try (BufferedReader body = new BufferedReader(
                    new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
                assertThat(body.readLine()).isEqualTo("event:connected");

                long start = System.nanoTime();
                context.close();
                Duration took = Duration.ofNanos(System.nanoTime() - start);

                assertThat(took).isLessThan(SHUTDOWN_WAIT.dividedBy(2));
                // 끊긴 게 아니라 정상적으로 끝난 스트림이다 — 잘렸으면 여기서 IOException 이 난다.
                while (body.readLine() != null) { }
            }
        } finally {
            context.close();
        }
    }

    @Configuration
    @ImportAutoConfiguration({TomcatServletWebServerAutoConfiguration.class, DispatcherServletAutoConfiguration.class,
            WebMvcAutoConfiguration.class, HttpMessageConvertersAutoConfiguration.class, LifecycleAutoConfiguration.class})
    @Import({TrainerConnectionRegistry.class, StreamController.class})
    static class TestApp {
    }

    @RestController
    static class StreamController {
        private final TrainerConnectionRegistry registry;

        StreamController(TrainerConnectionRegistry registry) {
            this.registry = registry;
        }

        @GetMapping("/stream")
        SseEmitter stream() throws IOException {
            SseEmitter emitter = new SseEmitter(0L);
            registry.register(1L, emitter);
            emitter.send(SseEmitter.event().name("connected").data("connected"));
            return emitter;
        }
    }
}
