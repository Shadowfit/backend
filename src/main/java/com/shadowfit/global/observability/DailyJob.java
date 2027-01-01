package com.shadowfit.global.observability;

import org.springframework.scheduling.support.CronExpression;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

/**
 * 하루 한 번 도는 작업. 실행 기록({@code job_runs})의 이름과 도는 시각의 정본이다 (#1453).
 *
 * <p>모두 «지금 상태» 를 보고 할 일을 정하므로 <b>빠진 날을 날짜별로 따로 돌릴 필요가 없다</b> — 가장 최근 것 한 번이
 * 지난 며칠 치를 메운다. 날짜별 결과를 만드는 작업(하루 집계 등)이 생기면 그 작업은 빠진 날마다 돌려야 하니 여기에 구분을 더한다.
 *
 * <p>1분·1시간마다 도는 작업(세션 타임아웃, outbox 정리·발행)은 다음 실행이 곧 메우므로 기록하지 않는다.
 * 작업을 없애면 {@code job_runs} 에서 그 이름의 행도 지운다 — 주간 요약이 «못 돈 날» 로 센다.
 */
public enum DailyJob {

    REPORT_POSE_RECOVERY("reportPoseRecovery", "대표 자세 보존본 복구", Cron.REPORT_POSE_RECOVERY, false),
    POSE_DATA_PARTITION("poseDataPartition", "좌표 월 파티션 정리", Cron.POSE_DATA_PARTITION, false),
    POSE_DATA_ORPHAN("poseDataOrphanMonitor", "주인 없는 좌표 세기", Cron.POSE_DATA_ORPHAN, true),
    APP_FUNNEL("appFunnel", "운동 화면 단계 집계", Cron.APP_FUNNEL, false),
    ERASURE_REPLAY("erasureReplay", "탈퇴 회원 재삭제", Cron.ERASURE_REPLAY, false),
    HEALTH_WITHDRAWAL_REPLAY("healthWithdrawalReplay", "거둔 건강정보 재삭제", Cron.HEALTH_WITHDRAWAL_REPLAY, false),
    DATA_RULE("dataRuleMonitor", "데이터 규칙 점검", Cron.DATA_RULE, true),
    ORPHAN_FILE("orphanFileMonitor", "파일과 DB 대조", Cron.ORPHAN_FILE, true),
    JUDGEMENT_DRIFT("judgementDriftMonitor", "판정이 달라졌는지 보기", Cron.JUDGEMENT_DRIFT, true),
    DERIVED_VALUE("derivedValueMonitor", "저장한 합계값 대조", Cron.DERIVED_VALUE, true);

    /** {@code @Scheduled} 가 상수만 받아서 따로 둔다. */
    public static final class Cron {
        public static final String REPORT_POSE_RECOVERY = "${pose-data.report-pose-recovery.cron:0 30 3 * * *}";
        public static final String POSE_DATA_PARTITION = "${pose-data.partition.check-cron:0 0 4 * * *}";
        public static final String POSE_DATA_ORPHAN = "${pose-data.orphan-monitor.check-cron:0 30 4 * * *}";
        public static final String ERASURE_REPLAY = "${shadowfit.erasure.replay-cron:0 40 4 * * *}";
        public static final String HEALTH_WITHDRAWAL_REPLAY = "${shadowfit.health-withdrawal.replay-cron:0 45 4 * * *}";
        public static final String APP_FUNNEL = "${app-events.funnel-cron:0 35 4 * * *}";
        public static final String DATA_RULE = "${data-rule-monitor.cron:0 40 4 * * *}";
        public static final String ORPHAN_FILE = "${orphan-file-monitor.cron:0 50 4 * * *}";
        public static final String JUDGEMENT_DRIFT = "${judgement-drift-monitor.cron:0 55 4 * * *}";
        public static final String DERIVED_VALUE = "${derived-value-monitor.cron:0 5 5 * * *}";

        private Cron() {
        }
    }

    /** 잠금({@code lockAtMostFor}) 중 가장 긴 값. 이보다 오래 «실행 중» 이면 도중에 죽은 것이다. */
    public static final Duration DEAD_AFTER = Duration.ofMinutes(30);

    private final String jobName;
    private final String label;
    private final String cron;
    private final boolean refreshAfterRestart;

    DailyJob(String jobName, String label, String cron, boolean refreshAfterRestart) {
        this.jobName = jobName;
        this.label = label;
        this.cron = cron;
        this.refreshAfterRestart = refreshAfterRestart;
    }

    /** ShedLock 잠금 이름과 같다. */
    public String jobName() {
        return jobName;
    }

    public String label() {
        return label;
    }

    /** 설정 자리표시자 그대로다. 쓰는 쪽이 풀어야 한다. */
    public String cronPlaceholder() {
        return cron;
    }

    /** 감시 작업은 값을 메모리에만 두어 재시작하면 0 이 된다(A7 실험). 그날 이미 성공했어도 켜진 뒤 한 번 더 돌린다. */
    public boolean refreshAfterRestart() {
        return refreshAfterRestart;
    }

    /** {@code now} 까지 시각이 된 가장 최근 날짜. 하루 한 번 도는 cron 만 다룬다. */
    public static LocalDate lastDue(String resolvedCron, LocalDateTime now) {
        LocalDate today = now.toLocalDate();
        return timeOn(resolvedCron, today).isAfter(now) ? today.minusDays(1) : today;
    }

    private static LocalDateTime timeOn(String resolvedCron, LocalDate day) {
        LocalDateTime next = CronExpression.parse(resolvedCron).next(day.atTime(LocalTime.MIDNIGHT).minusSeconds(1));
        if (next == null || !next.toLocalDate().equals(day)) {
            throw new IllegalArgumentException("매일 도는 cron 이 아니다: " + resolvedCron);
        }
        return next;
    }
}
