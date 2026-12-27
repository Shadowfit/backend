package com.shadowfit.service.report;

import com.shadowfit.dto.report.RejectedAttemptProjection;
import com.shadowfit.dto.report.detailreport.SessionDetailedAnalysis;
import com.shadowfit.dto.report.detailreport.WorstSectionDto;
import com.shadowfit.model.exercise.Session;
import com.shadowfit.model.report.Report;
import com.shadowfit.model.report.ReportPose;
import com.shadowfit.repository.exercise.PoseDataRepository;
import com.shadowfit.repository.report.ReportPoseRepository;
import com.shadowfit.repository.report.ReportRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

/**
 * 완료된 세션의 리포트를 만들어 저장한다. {@code SessionCompletionTx} 의 완료 트랜잭션 안에서만 부른다 —
 * 밖에서 부르면 {@code MANDATORY} 가 예외를 던져, 완료와 리포트가 따로 커밋되는 일을 막는다.
 */
@Component
@RequiredArgsConstructor
public class SessionReportWriter {

    private final SessionAnalyzer sessionAnalyzer;
    private final ReportRepository reportRepository;
    private final ReportPoseRepository reportPoseRepository;
    private final PoseDataRepository poseDataRepository;
    private final ObjectMapper objectMapper;

    /**
     * precompute-on-write (report-read-path.md §9) — 세션 완료 시점에 worst 회차와 회차별 추이를
     * 1회 계산해 reports에 저장. GET /reports/sessions/{id} 조회 때마다 pose_data를 재계산하던 것을
     * 제거하는 게 목적(db-deep-dive.md §B-3). applyComplete와 같은 트랜잭션(§9-2)이라 여기서 예외가
     * 나면 세션 완료 자체가 롤백된다(§9-3) — completeSession의 낙관적 락 재시도, AI 콜백 재전송이
     * 그대로 재시도 경로가 됨. pose_data가 아직 없는 경우는 계산기가 null·빈 리스트를 돌려주는
     * 정상 케이스라 예외가 아니다(§9-3에서 실패로 분류하지 않기로 함).
     *
     * <p><b>추이를 여기서 같이 계산하는 이유</b>: worst 와 재료(rep 그룹핑)가 같아 이미 읽어 온
     * 프레임으로 바로 나온다. 조회 시점에 계산하면 precompute 가 없애려던 pose_data 스캔이
     * 추이 때문에 되살아난다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void write(Session session, List<RejectedAttemptProjection> rejectedAttempts) {
        SessionDetailedAnalysis analysis = sessionAnalyzer.analyze(session, rejectedAttempts);

        Report report = new Report();
        report.setMember(session.getMember());
        report.setSession(session);
        // 다 비면 컬럼을 비워 둔다 — 읽기 경로가 "저장된 게 없다"로 보고 재계산을 시도하는데,
        // 프레임이 없어서 비었던 것이라면 재계산도 같은 결과라 손해가 없다.
        if (analysis.hasContent()) {
            try {
                report.setDetailedAnalysis(objectMapper.writeValueAsString(analysis));
            } catch (JacksonException e) {
                throw new IllegalStateException("리포트 분석 직렬화 실패 - 세션 " + session.getId(), e);
            }
        }
        reportRepository.save(report);

        preserveRepresentativePose(report, analysis.getWorstSection(), session);
    }

    /**
     * 대표 프레임의 좌표를 리포트 옆에 복사해 둔다 (V45, decisions/representative-frame-copy-and-raw-retention.md).
     *
     * <p>리포트가 읽는 좌표는 이 한 장뿐인데, 예전에는 {@code poseDataId} 만 남기고 조회 때마다 원본을 다시
     * 읽었다. 그러면 {@code pose_data} 파티션이 드롭된 뒤로는 리포트는 남는데 그림만 사라진다. 여기서 복사해 두면
     * 원본은 «세션이 끝날 때까지의 버퍼» 가 된다.
     *
     * <p>위 스캔은 여전히 좌표 없이 한다(projection). 좌표는 <b>고른 한 프레임만</b> PK 로 읽는다 —
     * 대부분의 프레임은 대표로 안 뽑히므로 스캔에 좌표를 싣는 비용은 여전히 버려지는 비용이다.
     *
     * <p>리포트 저장과 같은 트랜잭션이다. 멱등 가드({@code Session.complete})를 지난 뒤라 콜백 재전송에도
     * 리포트가 세션당 하나이고, 따라서 이 행도 하나다. 유효한 대표 프레임이 없으면 행을 안 만든다.
     */
    private void preserveRepresentativePose(Report report, WorstSectionDto worstSection, Session session) {
        if (worstSection == null || worstSection.getPoseDataId() == null) {
            return;
        }
        poseDataRepository.findJointCoordinatesById(worstSection.getPoseDataId(), session.getStartTime())
                .ifPresent(coordinates -> reportPoseRepository.save(ReportPose.of(report, coordinates)));
    }
}
