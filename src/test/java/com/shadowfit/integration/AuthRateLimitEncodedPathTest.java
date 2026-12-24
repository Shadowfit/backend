package com.shadowfit.integration;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.beans.factory.annotation.Value;

import java.net.URI;
import java.net.http.*;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;

/** 인코딩한 경로로 IP 시도 제한을 피할 수 없다 — 디코딩은 실제 Tomcat 이 하므로 포트를 띄워 본다. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:rate_limit_encoded;MODE=MySQL;IGNORECASE=TRUE;DB_CLOSE_DELAY=-1",
        "scheduling.enabled=false", "spring.grpc.server.enabled=false",
        "security.rate-limit.enabled=true", "security.rate-limit.ip-per-window=3", "security.rate-limit.window-seconds=3600"})
class AuthRateLimitEncodedPathTest {
    @Value("${local.server.port}") int port;

    List<Integer> hit(String path) throws Exception {
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            out.add(HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"email\":\"no" + i + "@test.com\",\"password\":\"password123\"}")).build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
        }
        return out;
    }

    @Test void 인코딩한_경로도_제한돼야한다() throws Exception {
        List<Integer> plain = hit("/member/login");
        List<Integer> encoded = hit("/member/%6Cogin");
        assertThat(plain).as("대조: 보통 경로").endsWith(429);
        assertThat(encoded).as("보통 경로=" + plain + ", 인코딩 경로").endsWith(429);
    }
}
