package com.shadowfit.service.report;

import com.shadowfit.global.observability.CorrelationIds;
import com.shadowfit.global.observability.DailyJob;
import com.shadowfit.global.observability.JobRunRecorder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 보존본({@code session_report_poses}, V45)이 빠진 리포트를 원본이 지워지기 전에 채운다 (#1168 리뷰 지적).
 *
 * <p><b>왜 빠지나</b> — 보존은 세션 완료 트랜잭션({@code SessionCompletionTx})이 한 번만 한다. V45 를 적용한 뒤
 * 이미지를 옛 버전으로 되돌리면(또는 교체 중 옛 버전이 아직 돌면) 그 사이 끝난 세션은 리포트만 생긴다. 새 버전을
 * 다시 올려도 완료 가드({@code Session.complete})에 걸려 다시 복사되지 않고, {@code pose_data} 파티션이
 * 드롭되면 그림이 영영 사라진다. 옛 버전도 대표 프레임의 id({@code worstSection.poseDataId})는 남기므로 그걸로 되찾는다.
 *
 * <p><b>V45 적용 이후에 만들어진 리포트만</b> 본다. 그 전 리포트는 «소급해서 채우지 않는다» 로 확정돼 있다
 * (decisions/representative-frame-copy-and-raw-retention.md §6 ②). 경계는 Flyway 이력의 적용 시각이다 —
 * 배포 시각을 사람이 적어 두지 않아도 되고, 백업에서 복원해도 같이 따라온다.
 *
 * <p><b>매일 03:30</b> — 파티션 정리(04:00) 앞이다. 원본은 최소 한 달 남으므로 하루 실패해도 다음 날 다시 한다.
 * 그래서 실패가 파티션 정리를 막지는 않는다(정리는 개인정보 파기 의무다).
 * Claude 선택(사용자 미확정): 배포 스크립트의 수동 단계가 아니라 매일 도는 작업으로 둔 것, 시각 03:30.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReportPoseRecovery {

    /** 보존 표를 만든 마이그레이션. 이 버전이 적용된 시각부터가 «보존하기로 한» 리포트다. */
    private static final String PRESERVATION_VERSION = "45";

    // 대표 프레임이 없던 세션은 poseDataId 가 없어(또는 JSON null) 후보가 아니다 — 새 버전이 정상적으로 안 만든 행이다.
    private static final String FIND_MISSING = """
            SELECT r.id
              FROM session_reports r
              LEFT JOIN session_report_poses rp ON rp.report_id = r.id
             WHERE rp.report_id IS NULL
               AND r.created_at >= (SELECT MIN(h.installed_on) FROM flyway_schema_history h
                                     WHERE h.version = ? AND h.success = 1)
               AND JSON_VALUE(r.detailed_analysis, '$.worstSection.poseDataId') IS NOT NULL
            """;

    // created_at = start_time 은 pose_data 의 앵커다(PoseDataRepository 클래스 주석). session_id 는 남의 좌표를
    // 붙이지 않으려는 확인이다 — id 하나를 JSON 에서 꺼내 쓰므로 한 번 더 맞춰 본다.
    private static final String COPY_ONE = """
            INSERT INTO session_report_poses (report_id, joint_coordinates)
            SELECT r.id, p.joint_coordinates
              FROM session_reports r
              JOIN exercise_sessions s ON s.id = r.session_id
              JOIN pose_data p ON p.id = JSON_VALUE(r.detailed_analysis, '$.worstSection.poseDataId' RETURNING UNSIGNED)
                              AND p.created_at = s.start_time
                              AND p.session_id = s.id
             WHERE r.id = ?
            """;

    private final JdbcTemplate jdbcTemplate;
    private final JobRunRecorder jobRuns;

    @Scheduled(cron = DailyJob.Cron.REPORT_POSE_RECOVERY, zone = "Asia/Seoul")
    @SchedulerLock(name = "reportPoseRecovery", lockAtMostFor = "PT20M", lockAtLeastFor = "PT1M")
    public void daily() {
        try (CorrelationIds.Scope tick = CorrelationIds.startTask("report-pose-recovery")) {
            jobRuns.record(DailyJob.REPORT_POSE_RECOVERY, this::recoverMissing);
        }
    }

    /**
     * 리포트마다 따로 커밋한다 — 한 건이 실패해도(그 사이 회원이 탈퇴해 리포트가 지워지는 등) 나머지는 남는다.
     *
     * @return 이번에 채운 리포트 수. 원본이 이미 지워진 리포트는 채울 것이 없어 세지 않는다
     */
    public int recoverMissing() {
        List<Long> missing = jdbcTemplate.queryForList(FIND_MISSING, Long.class, PRESERVATION_VERSION);
        int recovered = 0;
        for (Long reportId : missing) {
            try {
                recovered += jdbcTemplate.update(COPY_ONE, reportId);
            } catch (DataAccessException e) {
                log.warn("대표 자세 보존본 복구 건너뜀 - 리포트 {}", reportId, e);
            }
        }
        if (recovered > 0) {
            log.warn("보존본이 빠진 리포트 {}건 중 {}건을 원본에서 채웠다 — 옛 버전이 완료한 세션이다", missing.size(), recovered);
        }
        return recovered;
    }
}
