package com.shadowfit.service.exercise;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;

/**
 * 점검 안내 파일(infra/host/maintenance/maintenance.py 가 쓴다)을 읽어 새 운동을 막을 때인지 본다 (#1470).
 *
 * <p>점검 30분 전부터 새로 시작하는 것만 막는다. 하던 운동은 끝까지 받는다. 끝나는 시각이 지나면 파일이 남아 있어도 막지 않는다 —
 * 지우는 것을 잊어도 서비스가 잠기지 않는다. 파일을 못 읽어도 막지 않는다.
 *
 * <p>Claude 선택(사용자 미확정): 30분.
 */
@Slf4j
@Component
public class MaintenanceWindow {

    static final Duration DRAIN = Duration.ofMinutes(30);

    private final Path file; // null 이면 이 기능이 꺼져 있다(개발·시험)
    private final ObjectMapper mapper;
    private final Clock clock;

    public MaintenanceWindow(@Value("${service-status.file:}") String file, ObjectMapper mapper, Clock clock) {
        this.file = file.isBlank() ? null : Path.of(file);
        this.mapper = mapper;
        this.clock = clock;
    }

    public boolean blocksNewSessions() {
        if (file == null) {
            return false;
        }
        try {
            JsonNode status = mapper.readTree(Files.readString(file));
            Instant from = OffsetDateTime.parse(status.path("startsAt").asString()).toInstant().minus(DRAIN);
            Instant until = OffsetDateTime.parse(status.path("endsAt").asString()).toInstant();
            Instant now = clock.instant();
            return !now.isBefore(from) && now.isBefore(until);
        } catch (NoSuchFileException e) {
            return false; // 평소
        } catch (Exception e) {
            log.warn("점검 안내 파일을 읽지 못했다 — 새 운동을 막지 않는다: {}", file, e);
            return false;
        }
    }
}
