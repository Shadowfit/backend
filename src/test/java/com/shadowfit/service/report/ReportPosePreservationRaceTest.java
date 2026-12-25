package com.shadowfit.service.report;

import com.shadowfit.global.security.config.JacksonConfig;
import com.shadowfit.dto.report.detailreport.SessionDetailedAnalysis;
import com.shadowfit.dto.report.detailreport.SessionReportResponseDto;
import com.shadowfit.grpc.PoseDataRequest;
import com.shadowfit.grpc.SessionCompleteRequest;
import com.shadowfit.model.exercise.Category;
import com.shadowfit.model.exercise.Exercise;
import com.shadowfit.model.exercise.Session;
import com.shadowfit.model.exercise.Status;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.SelectedPersona;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.model.report.Report;
import com.shadowfit.repository.exercise.CategoryRepository;
import com.shadowfit.repository.exercise.ExercisesRepository;
import com.shadowfit.repository.exercise.PoseDataRepository;
import com.shadowfit.repository.exercise.SessionRepository;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.repository.report.ReportPoseRepository;
import com.shadowfit.repository.report.ReportRepository;
import com.shadowfit.service.exercise.PoseDataService;
import com.shadowfit.service.exercise.SessionService;
import com.shadowfit.support.MySqlContainerSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 대표 프레임 보존(V45, decisions/representative-frame-copy-and-raw-retention.md)이 실 MySQL 에서
 * 약속대로 도는가 — 원본이 지워진 뒤에도 리포트에 좌표가 남고, 리포트가 지워지면 보존본도 같이 지워진다.
 *
 * <p><b>왜 H2 로는 안 되는가</b> — 셋이 다 벤더 동작이다.
 * <ul>
 *   <li><b>JSON 열에 문자열을 넣을 때의 해석.</b> MySQL 은 문자열을 JSON 문서로 파싱해 넣고, H2 는
 *       «JSON 문자열» 로 한 겹 감싼다. 그래서 H2 에서는 «읽어서 다시 넣는» 복사가 한 겹 더 감긴 값을
 *       만든다 — 복사본이 원본과 <b>같은 문서</b>인지는 여기서만 정확히 확인된다.</li>
 *   <li><b>FK CASCADE 의 실물.</b> session → session_reports → session_report_poses 로 이어지는 삭제.</li>
 *   <li><b>V45 이 엔티티와 맞는가.</b> 이 프로파일은 {@code ddl-auto: validate} 다.</li>
 * </ul>
 *
 * <p>Docker 가 없으면 «건너뜀» ({@link MySqlContainerSupport}).
 */
@SpringBootTest(properties = {"scheduling.enabled=false", "spring.grpc.server.enabled=false"})
@ActiveProfiles("race")
@DisplayName("대표 프레임 보존 — 원본 TTL 밖에 남고, 리포트와 같이 지워진다 (실 MySQL)")
class ReportPosePreservationRaceTest extends MySqlContainerSupport {

    @Autowired private PoseDataService poseDataService;
    @Autowired private SessionService sessionService;
    @Autowired private ReportService reportService;
    @Autowired private ReportPoseRecovery reportPoseRecovery;
    @Autowired private MemberRepository memberRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private ExercisesRepository exercisesRepository;
    @Autowired private SessionRepository sessionRepository;
    @Autowired private PoseDataRepository poseDataRepository;
    @Autowired private ReportRepository reportRepository;
    @Autowired private ReportPoseRepository reportPoseRepository;
    @Autowired private JdbcTemplate jdbcTemplate;

    private Member member;
    private Exercise exercise;
    private Session session;

    @BeforeEach
    void setUp() {
        member = memberRepository.saveAndFlush(Member.builder().email("report-pose@test.com").username("report-pose")
                .password("dummy").selectedPersona(SelectedPersona.BEGINNER).role(UserRole.USER).build());
        Category category = categoryRepository.findByName("LOWER")
                .orElseGet(() -> categoryRepository.save(Category.builder().name("LOWER").build()));
        exercise = exercisesRepository.saveAndFlush(Exercise.builder().name("스쿼트").category(category)
                .expectedDurationMinutes(15).build());
        session = newSession();
    }

    @AfterEach
    void tearDown() {
        // ddl-auto: validate 프로파일이라 롤백에 기대지 않고 직접 지운다. pose_data 는 파티션 표라 FK 가 없어
        // 세션을 지워도 안 따라간다 — 먼저 지운다. 회원은 세션·리포트·보존본을 CASCADE 로 데려간다.
        jdbcTemplate.update("DELETE FROM pose_data WHERE session_id IN (SELECT id FROM exercise_sessions WHERE member_id = ?)",
                member.getId());
        jdbcTemplate.update("DELETE FROM exercise_sessions WHERE member_id = ?", member.getId());
        jdbcTemplate.update("DELETE FROM exercises WHERE id = ?", exercise.getId());
        jdbcTemplate.update("DELETE FROM users WHERE id = ?", member.getId());
    }

    @Test
    @DisplayName("완료 시 대표 프레임이 복사되고 — 원본을 지워도 리포트에 좌표가 남고 — 세션을 지우면 보존본도 사라진다")
    void preservedPose_survivesRawDeletion_andDiesWithReport() throws Exception {
        Long sessionId = session.getId();
        Report report = completeWithTwoReps();
        Session completed = sessionRepository.findById(sessionId).orElseThrow();
        Long representativeId = representativeId(report);
        assertThat(representativeId).as("worst 회차의 대표 프레임 id 가 precompute 에 남아야 한다").isNotNull();
        // 같은 회차의 다른 프레임을 복사해도 잡히려면, 저장된 rep2 행이 둘 이상이고 좌표가 서로 달라야 한다.
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(DISTINCT CAST(joint_coordinates AS CHAR)) FROM pose_data "
                + "WHERE session_id = ? AND rep_number = 2", Integer.class, sessionId))
                .as("rep2 안의 프레임이 값으로 구분돼야 한다").isGreaterThan(1);

        // 1) 복사본 = worst 가 가리키는 그 원본 행의 좌표. 문자열까지 같다 — 둘 다 MySQL 이 정규화한 문서다.
        String original = poseDataRepository.findJointCoordinatesById(representativeId, completed.getStartTime())
                .orElseThrow();
        String preserved = reportPoseRepository.findJointCoordinatesByReportId(report.getId()).orElseThrow();
        assertThat(preserved).isEqualTo(original);
        assertThat(preserved).as("rep2 의 좌표여야 한다").contains("0.22");

        // 2) 문자열로 한 겹 감긴 것이 아니라 JSON 문서로 들어갔다(H2 는 여기서 갈린다).
        String jsonType = jdbcTemplate.queryForObject(
                "SELECT JSON_TYPE(joint_coordinates) FROM session_report_poses WHERE report_id = ?",
                String.class, report.getId());
        assertThat(jsonType).isEqualTo("ARRAY");

        // 3) 원본이 사라져도(파티션 DROP 과 같은 결과) 리포트 응답에 좌표가 그대로 실린다 — 이 변경의 목적.
        jdbcTemplate.update("DELETE FROM pose_data WHERE session_id = ?", sessionId);
        SessionReportResponseDto response = reportService.getSessionReport(sessionId, member.getId());
        assertThat(response.getWorstSection().getJointCoordinates()).isEqualTo(original);

        // 4) 좌표는 리포트보다 오래 남지 않는다 — session → session_reports → session_report_poses CASCADE.
        sessionService.deleteSession(sessionId, member.getId());
        Integer left = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM session_report_poses WHERE report_id = ?", Integer.class, report.getId());
        assertThat(left).isZero();
    }

    @Test
    @DisplayName("옛 버전이 완료해 보존본이 빠진 리포트 — 복구가 원본에서 채우고, 원본이 지워져도 좌표가 남는다")
    void recovery_fillsReportCompletedByOldVersion() throws Exception {
        Report report = completeWithTwoReps();
        String original = preserved(report);
        dropPreserved(report);

        reportPoseRecovery.recoverMissing();

        assertThat(preserved(report)).as("완료 때 복사했을 그 프레임이어야 한다").isEqualTo(original);
        reportPoseRecovery.recoverMissing(); // 매일 도는 작업이다 — 다시 돌아도 그대로여야 한다
        assertThat(preserved(report)).isEqualTo(original);

        jdbcTemplate.update("DELETE FROM pose_data WHERE session_id = ?", session.getId());
        SessionReportResponseDto response = reportService.getSessionReport(session.getId(), member.getId());
        assertThat(response.getWorstSection().getJointCoordinates()).isEqualTo(original);
    }

    @Test
    @DisplayName("V45 전에 만들어진 리포트는 복구가 채우지 않는다 — 소급하지 않기로 한 결정(§6 ②)")
    void recovery_leavesReportsBeforeV45() throws Exception {
        Report report = completeWithTwoReps();
        dropPreserved(report);
        jdbcTemplate.update("UPDATE session_reports SET created_at = (SELECT installed_on - INTERVAL 1 SECOND "
                + "FROM flyway_schema_history WHERE version = '45') WHERE id = ?", report.getId());

        reportPoseRecovery.recoverMissing();

        assertThat(reportPoseRepository.findJointCoordinatesByReportId(report.getId())).isEmpty();
    }

    @Test
    @DisplayName("원본이 이미 지워진 리포트는 채우지 않고 지나가며, 다른 리포트의 복구를 막지 않는다")
    void recovery_skipsWhenRawIsGone() throws Exception {
        Report gone = completeWithTwoReps();
        dropPreserved(gone);
        jdbcTemplate.update("DELETE FROM pose_data WHERE session_id = ?", session.getId());
        Session first = session;
        session = newSession();
        Report recoverable = completeWithTwoReps();
        dropPreserved(recoverable);

        reportPoseRecovery.recoverMissing();

        assertThat(first.getId()).isNotEqualTo(session.getId());
        assertThat(reportPoseRepository.findJointCoordinatesByReportId(gone.getId())).isEmpty();
        assertThat(reportPoseRepository.findJointCoordinatesByReportId(recoverable.getId())).isPresent();
    }

    /** rep1 = 80 (15프레임) / rep2 = 75 (10프레임) → worst 는 rep2. 좌표는 rep 마다, 프레임마다 다르다. */
    private Report completeWithTwoReps() {
        Long sessionId = session.getId();
        poseDataService.savePoseDataBatch(sessionId, frames(1, 15, 80.0, 0.11));
        poseDataService.savePoseDataBatch(sessionId, frames(2, 10, 75.0, 0.22));
        sessionService.completeSession(SessionCompleteRequest.newBuilder().setSessionId(sessionId)
                .setTotalReps(2).setAvgSyncRate(77.5).setMaxSyncRate(80).setMinSyncRate(75)
                .setCaloriesBurned(0.0).setDifficultyLevel(1).build());
        return reportRepository.findBySessionId(sessionId).orElseThrow();
    }

    private static Long representativeId(Report report) throws Exception {
        return JacksonConfig.createMapper().readValue(report.getDetailedAnalysis(), SessionDetailedAnalysis.class)
                .getWorstSection().getPoseDataId();
    }

    private String preserved(Report report) {
        return reportPoseRepository.findJointCoordinatesByReportId(report.getId()).orElseThrow();
    }

    /** 옛 버전이 완료한 상태를 만든다 — 리포트와 poseDataId 는 있고 보존본만 없다. */
    private void dropPreserved(Report report) {
        assertThat(jdbcTemplate.update("DELETE FROM session_report_poses WHERE report_id = ?", report.getId())).isEqualTo(1);
    }

    private Session newSession() {
        return sessionRepository.saveAndFlush(Session.builder().member(member).exercise(exercise)
                .referenceSource("https://youtu.be/dummy").startTime(LocalDateTime.now())
                .status(Status.IN_PROGRESS).totalReps(0).difficultyLevel(1).build());
    }

    private List<PoseDataRequest> frames(int repNumber, int count, double syncRate, double x) {
        List<PoseDataRequest> frames = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            frames.add(PoseDataRequest.newBuilder().setRepNumber(repNumber)
                    .setTimestampSec(repNumber * 10 + i * 0.1)
                    .setJointCoordinates("[{\"index\":11,\"x\":" + (x + i * 0.001) + ",\"y\":0.5,\"z\":0.0,\"visibility\":1.0}]")
                    .setSyncRate(syncRate).setFeedbackMessage("자세 양호").build());
        }
        return frames;
    }
}
