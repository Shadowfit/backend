package com.shadowfit.service.exercise;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("점검 안내 — 새 운동을 막는 때 (#1470)")
class MaintenanceWindowTest {

    @TempDir Path dir;

    private boolean blocksAt(String utc) {
        return new MaintenanceWindow(dir.resolve("service-status.json").toString(), new JsonMapper(),
                Clock.fixed(Instant.parse(utc), ZoneOffset.UTC)).blocksNewSessions();
    }

    @Test
    @DisplayName("시작 30분 전부터 끝나는 시각 앞까지만 막는다 — 파일을 안 지워도 저절로 풀린다")
    void window() throws IOException {
        // 한국 시각 02:00~03:00 = UTC 17:00~18:00
        Files.writeString(dir.resolve("service-status.json"),
                "{\"startsAt\":\"2027-01-05T02:00:00+09:00\",\"endsAt\":\"2027-01-05T03:00:00+09:00\"}");
        assertThat(blocksAt("2027-01-04T16:29:59Z")).isFalse();
        assertThat(blocksAt("2027-01-04T16:30:00Z")).isTrue();
        assertThat(blocksAt("2027-01-04T17:59:59Z")).isTrue();
        assertThat(blocksAt("2027-01-04T18:00:00Z")).isFalse();
    }

    @Test
    @DisplayName("파일이 없거나 깨졌거나 설정이 비었으면 막지 않는다")
    void missingOrBroken() throws IOException {
        assertThat(blocksAt("2027-01-04T17:00:00Z")).isFalse();
        for (String broken : new String[]{"", "{", "{}", "{\"startsAt\":\"내일\",\"endsAt\":\"모레\"}"}) {
            Files.writeString(dir.resolve("service-status.json"), broken);
            assertThat(blocksAt("2027-01-04T17:00:00Z")).as(broken).isFalse();
        }
        assertThat(new MaintenanceWindow("", new JsonMapper(), Clock.systemUTC()).blocksNewSessions()).isFalse();
    }
}
