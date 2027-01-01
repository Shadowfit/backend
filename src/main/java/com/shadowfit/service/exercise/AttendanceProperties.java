package com.shadowfit.service.exercise;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 출석 계산 설정 — {@code application.yml} 의 {@code attendance} 블록. 이 클래스는 받기만 한다.
 */
@Component
@ConfigurationProperties(prefix = "attendance")
@Getter
@Setter
public class AttendanceProperties {

    /** 여러 회원의 streak 를 어떻게 읽나. */
    public enum StreakStrategy {
        /** 회원마다 커서 쿼리(후보 a) — 쿼리 수가 회원 수에 비례한다. 비교 측정용. */
        PER_MEMBER,
        /** 전원을 기간 단위로 한 번에({@link AttendanceService#currentStreaks}). */
        BATCH
    }

    /**
     * 기본 {@link StreakStrategy#BATCH}. 근거와 전후 쿼리 수: friend-status-streak-fanout-experiment-design.md §10.
     */
    private StreakStrategy streakStrategy = StreakStrategy.BATCH;
}
