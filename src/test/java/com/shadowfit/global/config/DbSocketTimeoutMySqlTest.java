package com.shadowfit.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.shadowfit.support.MySqlContainerSupport;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 앱 풀에는 DB 소켓 타임아웃이 걸리고 Flyway 연결에는 안 걸린다 — {@code docs/decisions/db-socket-timeout.md}.
 *
 * <p>시험 리소스의 같은 이름 파일이 운영 {@code application.yml} 을 가리므로, 운영 파일을 직접 읽어 자동 설정에 넣는다.
 * 다른 시험이 쓰는 스키마를 건드리지 않게 전용 스키마를 만들고 지운다.
 */
class DbSocketTimeoutMySqlTest extends MySqlContainerSupport {

    private static final String SCHEMA = "socket_timeout_probe";
    private static final String PROPS = "spring.datasource.hikari.data-source-properties.";

    @TempDir
    Path migrations;

    @BeforeEach
    void createSchema() throws Exception {
        root("CREATE DATABASE " + SCHEMA);
    }

    @AfterEach
    void dropSchema() throws Exception {
        root("DROP DATABASE IF EXISTS " + SCHEMA);
    }

    @Test
    @DisplayName("운영 설정: 풀의 socketTimeout 이 서버의 락 대기 한도(innodb_lock_wait_timeout)보다 길다")
    void socketTimeoutIsLongerThanLockWait() {
        runner().run(ctx -> {
            assertThat(ctx).hasNotFailed();
            var props = ctx.getBean(HikariDataSource.class).getDataSourceProperties();
            long lockWaitSec = ctx.getBean(JdbcTemplate.class)
                    .queryForObject("SELECT @@innodb_lock_wait_timeout", Long.class);
            // 짧으면 락 대기가 1205 가 아니라 연결 끊김으로 끝나 ExerciseGrpcService 의 재시도가 못 받는다.
            assertThat(Long.parseLong(props.getProperty("socketTimeout"))).isGreaterThan(lockWaitSec * 1000);
            assertThat(Long.parseLong(props.getProperty("connectTimeout"))).isBetween(1L, 30_000L);
            // 드라이버까지 실제로 내려갔는지
            try (Connection c = ctx.getBean(HikariDataSource.class).getConnection()) {
                assertThat(c.getNetworkTimeout()).isEqualTo(Integer.parseInt(props.getProperty("socketTimeout")));
            }
        });
    }

    @Test
    @DisplayName("풀의 쿼리는 상한에서 끊기지만, 상한보다 긴 마이그레이션은 끝까지 돈다")
    void timeoutCutsPoolQueryButNotMigration() throws Exception {
        Files.writeString(migrations.resolve("V3__slow.sql"), "CREATE TABLE done_marker (id INT);\nDO SLEEP(4);\n");

        runner().withPropertyValues(PROPS + "socketTimeout=2000").run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx.getBean(Flyway.class).info().current().getVersion().getVersion()).isEqualTo("3");

            JdbcTemplate jdbc = ctx.getBean(JdbcTemplate.class);
            assertThatThrownBy(() -> jdbc.execute("DO SLEEP(4)")).hasStackTraceContaining("Read timed out");
            // 끊긴 연결은 버려지고 풀은 계속 쓸 수 있다
            assertThat(jdbc.queryForObject("SELECT 1", Integer.class)).isEqualTo(1);
        });
    }

    private ApplicationContextRunner runner() {
        return new ApplicationContextRunner()
                .withInitializer(ctx -> {
                    try {
                        new YamlPropertySourceLoader()
                                .load("prod-yml", new FileSystemResource("src/main/resources/application.yml"))
                                .forEach(ctx.getEnvironment().getPropertySources()::addLast);
                    } catch (java.io.IOException e) {
                        throw new java.io.UncheckedIOException(e);
                    }
                })
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class,
                        JdbcTemplateAutoConfiguration.class,
                        FlywayAutoConfiguration.class))
                .withPropertyValues(
                        "DB_HOST=" + MYSQL.getHost(),
                        "DB_PORT=" + MYSQL.getMappedPort(3306),
                        "DB_NAME=" + SCHEMA,
                        "DB_USERNAME=root",
                        "DB_PASSWORD=" + MYSQL.getPassword(),
                        "spring.flyway.locations=filesystem:" + migrations.toAbsolutePath());
    }

    private static void root(String sql) throws Exception {
        try (Connection c = DriverManager.getConnection(MYSQL.getJdbcUrl(), "root", MYSQL.getPassword());
             Statement s = c.createStatement()) {
            s.execute(sql);
        }
    }
}
