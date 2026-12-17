package com.shadowfit.global.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/**
 * 운영 Flyway 연결이 메타데이터 락(MDL)을 오래 기다리지 않는다 — {@code docs/decisions/large-table-ddl-in-deploy.md} §3.
 *
 * <p>MySQL 의 {@code lock_wait_timeout} 기본값은 1년이다. Flyway 의 ALTER 가 MDL 을 기다리는 동안 그 표의 다른 조회도 전부
 * 뒤에 줄을 서고, 부팅이 5분 헬스 대기를 넘기면 배포는 롤백되는데 기다리던 DDL 은 서버에 남는다. 이 설정이 빠지면
 * 그 상태로 조용히 돌아가므로 운영 {@code application.yml} 을 직접 읽어 확인한다 (시험 리소스의 같은 이름 파일이
 * 운영 파일을 가려서, 스프링 컨텍스트로는 운영 값을 볼 수 없다).
 */
class FlywayLockWaitTimeoutConfigTest {

    @Test
    @DisplayName("운영 application.yml 의 Flyway init-sqls 가 lock_wait_timeout 을 1~60초로 건다")
    @SuppressWarnings("unchecked")
    void flywaySetsShortLockWaitTimeout() throws Exception {
        Map<String, Object> root = new Yaml().load(Files.readString(Path.of("src/main/resources/application.yml")));
        Map<String, Object> flyway = (Map<String, Object>) ((Map<String, Object>) root.get("spring")).get("flyway");
        Object initSqls = flyway.get("init-sqls");
        assertThat(initSqls).as("spring.flyway.init-sqls 가 없다").isNotNull();

        String sql = initSqls instanceof List<?> l ? String.join(";", l.stream().map(String::valueOf).toList()) : String.valueOf(initSqls);
        Matcher m = Pattern.compile("(?i)SET\\s+SESSION\\s+lock_wait_timeout\\s*=\\s*(\\d+)").matcher(sql);
        assertThat(m.find()).as("init-sqls 에 SET SESSION lock_wait_timeout = N 이 없다: " + sql).isTrue();
        // 60초를 넘기면 5분 헬스 대기 안에서 실패를 알리기 어렵고, 그동안 뒤에 줄 선 조회가 같이 멈춘다.
        assertThat(Integer.parseInt(m.group(1))).isBetween(1, 60);
    }
}
