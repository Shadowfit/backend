package com.shadowfit.service.report;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shadowfit.dto.report.detailreport.ComparisonWithPreviousDto;
import com.shadowfit.dto.report.detailreport.ExerciseSyncRateDto;
import com.shadowfit.dto.report.detailreport.SessionDetailedAnalysis;
import com.shadowfit.dto.report.detailreport.SessionReportResponseDto;
import com.shadowfit.dto.report.detailreport.WorstSectionDto;
import com.shadowfit.dto.report.PoseFrameProjection;
import com.shadowfit.dto.report.RejectedAttemptProjection;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.global.util.SetSummaryFormatter;
import com.shadowfit.model.exercise.SessionSet;
import com.shadowfit.repository.exercise.SessionSetRepository;
import com.shadowfit.dto.report.detailreport.SessionSetDto;
import com.shadowfit.model.exercise.Session;
import com.shadowfit.model.exercise.Status;
import com.shadowfit.model.report.Report;
import com.shadowfit.repository.exercise.PoseDataRepository;
import com.shadowfit.repository.exercise.RejectedAttemptRepository;
import com.shadowfit.repository.report.ReportPoseRepository;
import com.shadowfit.repository.report.ReportRepository;
import com.shadowfit.repository.exercise.SessionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Service
@RequiredArgsConstructor
@Slf4j
public class ReportService {
    private final ReportRepository reportRepository;
    private final SessionRepository sessionRepository;
    private final PoseDataRepository poseDataRepository;
    private final SessionAnalysisCalculator sessionAnalysisCalculator;
    private final SquatDepthAnalysisCalculator squatDepthAnalysisCalculator;
    private final LungeDepthAnalysisCalculator lungeDepthAnalysisCalculator;
    private final SquatTrunkLeanAnalysisCalculator squatTrunkLeanAnalysisCalculator;
    private final LungeTrunkLeanAnalysisCalculator lungeTrunkLeanAnalysisCalculator;
    private final LungeStepLengthAnalysisCalculator lungeStepLengthAnalysisCalculator;
    private final ObjectMapper objectMapper;
    private final SessionSetRepository sessionSetRepository;
    private final RejectedAttemptRepository rejectedAttemptRepository;
    private final ReportPoseRepository reportPoseRepository;

    @Transactional(readOnly = true)
    public SessionReportResponseDto getSessionReport(Long sessionId, Long currentMemberId) {
        log.info("세션 리포트 생성 시작 - 세션 ID: {}", sessionId);

        // 1. 기초 세션 정보 및 운동 조회 — 소유권을 WHERE절에 박아 조회 후 검증(fetch-then-check) 회피.
        // 존재하지 않는 세션·남의 세션 둘 다 동일하게 SESSION_NOT_FOUND(존재 여부 비공개).
        Session currentSession = sessionRepository.findSessionWithExerciseByIdAndMemberId(sessionId, currentMemberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.SESSION_NOT_FOUND));

        // 2. AI 분석 리포트 엔티티 조회
        Report report = reportRepository.findBySessionId(sessionId)
                .orElseThrow(() -> new BusinessException(ErrorCode.REPORT_NOT_FOUND));

        // 3. 이전 동일 운동 세션 조회 — 지금 보는 세션보다 먼저 시작한 것만(자기 자신·나중 운동 제외)
        Optional<Session> lastSession = sessionRepository.findFirstByMemberIdAndExerciseIdAndStatusAndStartTimeBeforeOrderByStartTimeDesc(
                currentSession.getMember().getId(),
                currentSession.getExercise().getId(),
                Status.COMPLETED,
                currentSession.getStartTime()
        );

        return buildReportResponse(currentSession, report, lastSession);
    }


    private SessionReportResponseDto buildReportResponse(Session session, Report report,
                                                         Optional<Session> lastSession) {
        SessionReportResponseDto responseDto = SessionReportResponseDto.of(session, report);

        SessionDetailedAnalysis analysis = resolveDetailedAnalysis(session, report);
        WorstSectionDto worstSection = analysis.getWorstSection();
        attachJointCoordinates(worstSection, session, report);
        responseDto.setWorstSection(worstSection);
        responseDto.setRepTrend(analysis.getRepTrend() == null ? List.of() : analysis.getRepTrend());
        // 미인정 시도(V35) — 기록 이전에 저장된 리포트는 필드가 없어 0·빈 맵으로 읽힌다(그때는 기록하지 않았다).
        responseDto.setRejectedReps(analysis.getRejectedReps());
        responseDto.setRejectedRepsByReason(
                analysis.getRejectedRepsByReason() == null ? java.util.Map.of() : analysis.getRejectedRepsByReason());
        responseDto.setSquatDepthAnalysis(analysis.getSquatDepthAnalysis());
        responseDto.setLungeDepthAnalysis(analysis.getLungeDepthAnalysis());
        responseDto.setSquatTrunkLeanAnalysis(analysis.getSquatTrunkLeanAnalysis());
        responseDto.setLungeTrunkLeanAnalysis(analysis.getLungeTrunkLeanAnalysis());
        responseDto.setLungeStepLengthAnalysis(analysis.getLungeStepLengthAnalysis());
        List<SessionSet> sets = sessionSetRepository.findBySessionIdOrderBySetNo(session.getId());
        responseDto.setSyncRateDetails(buildSyncRateDetails(session, sets));
        responseDto.setSets(sets.stream().map(SessionSetDto::from).toList());
        lastSession.ifPresent(last ->
                responseDto.setComparisonWithPrevious(buildComparisonWithPrevious(session, last))
        );

        return responseDto;
    }

    /**
     * precompute-on-write(SessionService.applyComplete)가 세션 완료 시점에 이미 계산해 저장한
     * detailed_analysis가 있으면 그걸 읽기만 하고 pose_data는 스캔하지 않음(db-deep-dive.md §B-3).
     * precompute 이전에 생성된 리포트(시드 데이터 등)는 detailed_analysis가 비어 있으므로, 그 경우에만
     * 예전처럼 pose_data에서 즉석 계산 — 별도 백필 없이 하위호환(report-read-path.md §9-4).
     *
     * <p><b>구버전 형식 판정</b>: 예전엔 이 컬럼에 {@link WorstSectionDto} 를 그대로 넣었다. 그 행을
     * {@link SessionDetailedAnalysis} 로 읽으면 (a) 필드가 안 맞아 파싱 실패하거나 (b) ObjectMapper
     * 설정에 따라 전부 null 인 객체가 나온다. <b>두 경우를 모두</b> 재계산으로 흘린다 — (a)만 막으면
     * 나중에 누군가 {@code FAIL_ON_UNKNOWN_PROPERTIES} 를 끄는 순간 worst 가 조용히 사라진다.
     *
     * <p>반환은 항상 non-null 이다(필드는 비어 있을 수 있음). 호출부가 null 분기를 지지 않게 하려는 것.
     */
    private SessionDetailedAnalysis resolveDetailedAnalysis(Session session, Report report) {
        String detailedAnalysis = report.getDetailedAnalysis();
        if (detailedAnalysis != null && !detailedAnalysis.isBlank()) {
            try {
                SessionDetailedAnalysis parsed =
                        objectMapper.readValue(detailedAnalysis, SessionDetailedAnalysis.class);
                if (parsed.hasContent()) {
                    return parsed;
                }
                log.warn("세션 {} detailed_analysis 가 구버전 형식으로 판단됨 — pose_data 즉석 재계산으로 대체",
                        session.getId());
            } catch (Exception e) {
                log.warn("세션 {} detailed_analysis 파싱 실패 — pose_data 즉석 재계산으로 대체", session.getId(), e);
            }
        }
        List<PoseFrameProjection> poseFrames = poseDataRepository.findFramesBySessionId(session.getId(), session.getStartTime());
        // 미인정 시도(V35)도 완료 시점 precompute(SessionCompletionTx.precomputeReport)와 같은 자리에 섞는다.
        List<RejectedAttemptProjection> rejectedAttempts = rejectedAttemptRepository.findSummariesBySessionId(session.getId());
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

    /**
     * worst rep 대표 프레임의 자세 좌표를 <b>응답 직전에만</b> 채운다 (P5 Tier 0,
     * 32-deferred-items.md). 응답 DTO 를 <b>이 메서드 안에서만</b> 채운다 — {@link #getSessionReport} 가
     * {@code readOnly} 트랜잭션이라 이 mutation 은 DB 에 다시 저장되지 않는다.
     *
     * <p><b>읽는 순서</b> (decisions/representative-frame-copy-and-raw-retention.md):
     * <ol>
     *   <li><b>보존본</b>({@code session_report_poses}, V45) — 세션 완료 시점에 복사해 둔 한 장.
     *       {@code pose_data} 파티션이 드롭된 뒤에도 남는다.</li>
     *   <li><b>원본 폴백</b> — 보존본이 없는 리포트(V45 이전에 완료된 세션)는 예전처럼 {@code poseDataId} 로
     *       {@code pose_data} 한 행을 읽는다. 소급 복사를 하지 않기로 했으므로(같은 문서 ② A) 이 분기가
     *       그 리포트들의 그림을 원본이 남아 있는 동안 지켜준다. 원본 보존 기간이 지나면 도달해도 빈손이다.</li>
     * </ol>
     *
     * <p>둘 다 없으면 {@code jointCoordinates} 는 null 로 남고, 프론트는 그 필드가 없으면 화면을
     * 생략하는 쪽으로 계약돼 있다.
     */
    private void attachJointCoordinates(WorstSectionDto worstSection, Session session, Report report) {
        if (worstSection == null) {
            return;
        }
        Optional<String> preserved = reportPoseRepository.findJointCoordinatesByReportId(report.getId());
        if (preserved.isPresent()) {
            worstSection.setJointCoordinates(preserved.get());
            return;
        }
        if (worstSection.getPoseDataId() == null) {
            return;
        }
        poseDataRepository.findJointCoordinatesById(worstSection.getPoseDataId(), session.getStartTime())
                .ifPresent(worstSection::setJointCoordinates);
    }

    private List<ExerciseSyncRateDto> buildSyncRateDetails(Session session, List<SessionSet> sets) {
        double avgSyncRate = session.getAvgSyncRate() == null ? 0.0 : session.getAvgSyncRate().doubleValue();
        ExerciseSyncRateDto detail = new ExerciseSyncRateDto(
                session.getExercise().getId(),
                session.getExercise().getName(),
                SetSummaryFormatter.format(sets, session.getTotalReps()),
                avgSyncRate
        );
        return List.of(detail);
    }

    private ComparisonWithPreviousDto buildComparisonWithPrevious(Session current, Session last) {
        ComparisonWithPreviousDto dto = new ComparisonWithPreviousDto();
        dto.setSyncRateDiff(diffInt(current.getAvgSyncRate(), last.getAvgSyncRate()));
        dto.setWorkoutMinutesDiff(durationMinutes(current) - durationMinutes(last));
        // 칼로리는 null 을 0 으로 접지 않는다 — 체중을 몰라 못 잰 세션(null)과 비교하면 차이 자체가 없다.
        dto.setCaloriesDiff(current.getCaloriesBurned() == null || last.getCaloriesBurned() == null
                ? null : diffInt(current.getCaloriesBurned(), last.getCaloriesBurned()));
        return dto;
    }

    private int diffInt(java.math.BigDecimal current, java.math.BigDecimal previous) {
        double currentValue = current == null ? 0.0 : current.doubleValue();
        double previousValue = previous == null ? 0.0 : previous.doubleValue();
        return (int) Math.round(currentValue - previousValue);
    }

    private int durationMinutes(Session session) {
        if (session.getStartTime() == null || session.getEndTime() == null) return 0;
        return (int) java.time.Duration.between(session.getStartTime(), session.getEndTime()).toMinutes();
    }
}
