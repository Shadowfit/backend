package com.shadowfit.service.report;

import com.shadowfit.dto.report.PoseFrameProjection;
import com.shadowfit.dto.report.RejectedAttemptProjection;
import com.shadowfit.dto.report.detailreport.SessionDetailedAnalysis;
import com.shadowfit.model.exercise.Session;
import com.shadowfit.repository.exercise.PoseDataRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 세션의 상세 분석을 {@code pose_data} 에서 계산한다. 완료 시점 저장({@link SessionReportWriter})과, 저장된 분석이 없는 리포트의
 * 조회 시점 재계산({@link ReportService})이 같은 결과를 내도록 여기 하나로 모았다. 분석을 더할 때 묶는 곳도 여기뿐이다.
 */
@Component
@RequiredArgsConstructor
public class SessionAnalyzer {

    private final PoseDataRepository poseDataRepository;
    private final SessionAnalysisCalculator sessionAnalysisCalculator;
    private final SquatDepthAnalysisCalculator squatDepthAnalysisCalculator;
    private final LungeDepthAnalysisCalculator lungeDepthAnalysisCalculator;
    private final SquatTrunkLeanAnalysisCalculator squatTrunkLeanAnalysisCalculator;
    private final LungeTrunkLeanAnalysisCalculator lungeTrunkLeanAnalysisCalculator;
    private final LungeStepLengthAnalysisCalculator lungeStepLengthAnalysisCalculator;

    /**
     * 항상 non-null 이다. 프레임이 없거나 종목이 다르면 해당 필드만 null·빈 목록이다.
     *
     * <p>미인정 시도(V35)는 회차 추이·스쿼트 깊이·스쿼트 체간에 counted=false 로 섞인다. worst 구간은 인정 반복만 본다 —
     * 대표 프레임의 3D 자세가 pose_data 에만 있다. 런지 계산은 AI 가 런지에 미인정 시도를 보내지 않아 그대로다.
     */
    public SessionDetailedAnalysis analyze(Session session, List<RejectedAttemptProjection> rejectedAttempts) {
        List<PoseFrameProjection> poseFrames =
                poseDataRepository.findFramesBySessionId(session.getId(), session.getStartTime());
        return new SessionDetailedAnalysis(
                sessionAnalysisCalculator.calculate(session, poseFrames),
                sessionAnalysisCalculator.calculateRepTrend(poseFrames, rejectedAttempts),
                squatDepthAnalysisCalculator.calculate(session, poseFrames, rejectedAttempts),
                lungeDepthAnalysisCalculator.calculate(session, poseFrames),
                squatTrunkLeanAnalysisCalculator.calculate(session, poseFrames, rejectedAttempts),
                lungeTrunkLeanAnalysisCalculator.calculate(session, poseFrames),
                lungeStepLengthAnalysisCalculator.calculate(session, poseFrames),
                rejectedAttempts.size(),
                RejectedAttemptProjection.countByReason(rejectedAttempts));
    }
}
