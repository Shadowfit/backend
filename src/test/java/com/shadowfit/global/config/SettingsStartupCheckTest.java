package com.shadowfit.global.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("기동 점검 — 잘못된 설정값이면 서버가 뜨지 않는다")
class SettingsStartupCheckTest {

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner().withUserConfiguration(SettingsStartupCheck.class);

    @ParameterizedTest(name = "{0}={1} 거부")
    @CsvSource({
            "pose-data.partition.retention-buffer-months, 0",
            "pose-data.partition.retention-buffer-months, -1",
            "exercise.session.timeout.idle-minutes, 0",
            "moderation.auto-hide-threshold, 0",
            "outbox.publisher.batch-size, 0",
            "security.rate-limit.ip-per-window, 0",
            "shadowfit.pose.deadlock.max-retries, -1"
    })
    void rejects(String key, String value) {
        runner.withPropertyValues(key + "=" + value).run(context -> assertThat(context).getFailure()
                .rootCause().hasMessageContaining(key).hasMessageContaining(value));
    }

    @Test
    @DisplayName("틀린 값이 여럿이면 한 번에 모두 알려 준다")
    void reportsAll() {
        runner.withPropertyValues("exercise.session.timeout.idle-minutes=0", "push.expo.timeout-seconds=-3")
                .run(context -> assertThat(context).getFailure().rootCause()
                        .hasMessageContaining("idle-minutes").hasMessageContaining("push.expo.timeout-seconds"));
    }

    @Test
    @DisplayName("함께 지켜야 하는 규칙 — 주간 리포트 처리 시간, 토큰 수명")
    void relations() {
        Map<String, Long> ok = Map.of("outbox.weekly-report.batch-size", 3L, "llm.gemini.timeout-seconds", 10L,
                "outbox.weekly-report.lock-timeout-seconds", 60L, "jwt.expiration_time", 1800L, "jwt.refresh_expiration_time", 604800L);
        assertThat(SettingsStartupCheck.problems(ok::get)).isEmpty();

        Map<String, Long> bad = Map.of("outbox.weekly-report.batch-size", 4L, "llm.gemini.timeout-seconds", 10L,
                "outbox.weekly-report.lock-timeout-seconds", 60L, "jwt.expiration_time", 1800L, "jwt.refresh_expiration_time", 1800L);
        assertThat(SettingsStartupCheck.problems(bad::get)).hasSize(2)
                .anyMatch(p -> p.contains("batch-size(4)")).anyMatch(p -> p.contains("refresh_expiration_time"));
    }

    @Test
    @DisplayName("함께 지켜야 하는 규칙 — 푸시 묶음이 선점 시간의 절반을 넘으면 띄우지 않는다")
    void pushLease() {
        Map<String, Long> ok = Map.of("outbox.push.batch-size", 6L, "push.expo.timeout-seconds", 5L, "outbox.push.lock-timeout-seconds", 60L);
        assertThat(SettingsStartupCheck.problems(ok::get)).isEmpty();
        Map<String, Long> bad = Map.of("outbox.push.batch-size", 7L, "push.expo.timeout-seconds", 5L, "outbox.push.lock-timeout-seconds", 60L);
        assertThat(SettingsStartupCheck.problems(bad::get)).singleElement().asString().contains("outbox.push.batch-size(7)");
    }

    @Test
    @DisplayName("설정에 없는 값은 건너뛰고, 0 이 «안 함» 인 값은 받는다")
    void allowsMissingAndZero() {
        runner.run(context -> assertThat(context).hasNotFailed());
        runner.withPropertyValues("pose-data.inject-delay-ms=0", "shadowfit.pose.deadlock.max-retries=0")
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    @DisplayName("실제 운영 설정 파일은 통과하고, 점검하는 값이 파일에서 읽힌다")
    void realSettingsPass() throws Exception {
        // 시험용 application.yml 이 같은 이름으로 가리므로 원본 파일을 직접 읽는다
        Path main = Files.exists(Path.of("src/main/resources")) ? Path.of("src/main/resources") : Path.of("backend/src/main/resources");
        StandardEnvironment env = new StandardEnvironment();
        for (String name : new String[]{"application.yml", "application-prod.yml"}) {
            Resource file = new FileSystemResource(main.resolve(name));
            for (PropertySource<?> source : new YamlPropertySourceLoader().load(name, file)) {
                env.getPropertySources().addFirst(source);
            }
        }
        ConfigurationPropertySources.attach(env);

        assertThat(env.getProperty("pose-data.partition.retention-buffer-months", Long.class)).isEqualTo(1L);
        assertThat(env.getProperty("jwt.expiration_time", Long.class)).isNotNull();
        new SettingsStartupCheck(env).afterPropertiesSet();
    }
}
