package com.shadowfit.service.verdict;

import com.shadowfit.dto.common.PageResponse;
import com.shadowfit.dto.report.detailreport.LungeRepDepthDto;
import com.shadowfit.dto.report.detailreport.RepDepthDto;
import com.shadowfit.dto.report.detailreport.RepSyncRateDto;
import com.shadowfit.dto.report.detailreport.SessionReportResponseDto;
import com.shadowfit.dto.verdict.AdminVerdictReportDto;
import com.shadowfit.dto.verdict.VerdictReportDto;
import com.shadowfit.dto.verdict.VerdictReportRequestDto;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.model.exercise.Session;
import com.shadowfit.model.verdict.VerdictReport;
import com.shadowfit.model.verdict.VerdictReportStatus;
import com.shadowfit.model.verdict.VerdictTruth;
import com.shadowfit.repository.exercise.SessionFeedbackLogRepository;
import com.shadowfit.repository.exercise.SessionRepository;
import com.shadowfit.repository.verdict.VerdictReportRepository;
import com.shadowfit.service.member.AdminMemberService;
import com.shadowfit.service.report.ReportService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 판정 오류 신고(이슈 #1309, docs/decisions/verdict-report.md). 회원이 리포트의 회차 하나를 골라 보내고, 관리자가 정답을 정한다.
 *
 * <p>AI 판정은 앱이 보낸 값을 믿지 않고 서버의 리포트에서 읽어 함께 저장한다. 회차 하나에 한 건이라 따로 한도를 두지 않는다.
 */
@Service
@RequiredArgsConstructor
public class VerdictReportService {

    private final VerdictReportRepository verdictReportRepository;
    private final SessionRepository sessionRepository;
    private final SessionFeedbackLogRepository feedbackLogRepository;
    private final ReportService reportService;
    private final TransactionTemplate tx;
    private final Clock clock;

    /** 같은 회차에 다시 보내면 이유만 바뀐다. */
    public VerdictReportDto report(Long memberId, Long sessionId, VerdictReportRequestDto request) {
        if (request.reason().isForCounted() != request.counted()) {
            throw new BusinessException(ErrorCode.VERDICT_REASON_MISMATCH);
        }
        try {
            return tx.execute(s -> save(memberId, sessionId, request));
        } catch (DataIntegrityViolationException e) {
            // 더블탭 — 같은 회차를 다른 요청이 먼저 넣었다(UNIQUE). 다시 하면 있는 줄의 이유를 바꾼다.
            return tx.execute(s -> save(memberId, sessionId, request));
        }
    }

    private VerdictReportDto save(Long memberId, Long sessionId, VerdictReportRequestDto request) {
        // 남의 세션·없는 세션·아직 없는 리포트는 여기서 404.
        SessionReportResponseDto report = reportService.getSessionReport(sessionId, memberId);
        RepSyncRateDto rep = report.getRepTrend().stream()
                .filter(r -> r.isCounted() == request.counted()
                        && request.repNo().equals(r.isCounted() ? r.getRepNumber() : r.getAttemptNumber()))
                .findFirst()
                .orElseThrow(() -> new BusinessException(ErrorCode.VERDICT_REP_NOT_FOUND));

        VerdictReport existing = verdictReportRepository
                .findBySessionIdAndRepCountedAndRepNo(sessionId, request.counted(), request.repNo()).orElse(null);
        if (existing != null) {
            if (verdictReportRepository.changeReason(existing.getId(), request.reason()) == 0) {
                throw new BusinessException(ErrorCode.VERDICT_ALREADY_REVIEWED);
            }
            return new VerdictReportDto(request.counted(), request.repNo(), request.reason(), false);
        }

        // 교정 알림은 인정 회차 번호로 적힌다. 미인정 시도의 알림은 어느 시도 것인지 알 수 없어 비워 둔다.
        String feedback = !request.counted() ? "" : feedbackLogRepository.findBySessionIdOrderByOccurredAtAsc(sessionId).stream()
                .filter(l -> request.repNo().equals(l.getRepNumber()))
                .map(l -> l.getFeedbackType().name())
                .distinct()
                .collect(Collectors.joining(","));
        Session session = sessionRepository.getReferenceById(sessionId);
        // 운동한 때의 기준으로 본다. 규칙을 모르는 세션만 지금 종목의 기준을 쓴다.
        Double good = session.judgedSyncGood() != null ? session.judgedSyncGood() : report.getSyncGoodThreshold();
        return VerdictReportDto.from(verdictReportRepository.saveAndFlush(VerdictReport.builder()
                .session(session)
                .repCounted(request.counted()).repNo(request.repNo()).reason(request.reason())
                .aiGood(feedback.isEmpty() && (good == null || rep.getSyncRate() >= good))
                .aiSyncRate(rep.getSyncRate())
                .aiKneeAngle(kneeAngle(report, request))
                .aiFeedback(feedback.isEmpty() ? null : feedback)
                .aiRejectReason(rep.getRejectReason())
                .createdAt(now())
                .build()));
    }

    private static Double kneeAngle(SessionReportResponseDto report, VerdictReportRequestDto request) {
        if (report.getSquatDepthAnalysis() != null) {
            for (RepDepthDto d : report.getSquatDepthAnalysis().getRepDepths()) {
                if (d.isCounted() == request.counted()
                        && request.repNo().equals(d.isCounted() ? d.getRepNumber() : d.getAttemptNumber())) {
                    return d.getMinKneeAngle();
                }
            }
        }
        if (report.getLungeDepthAnalysis() != null && request.counted()) {
            for (LungeRepDepthDto d : report.getLungeDepthAnalysis().getRepDepths()) {
                if (request.repNo() == d.getRepNumber()) {
                    return d.getMinKneeAngle();
                }
            }
        }
        return null;
    }

    /** 이 세션에서 내가 보낸 것. */
    @Transactional(readOnly = true)
    public List<VerdictReportDto> mine(Long memberId, Long sessionId) {
        if (!sessionRepository.existsByIdAndMemberId(sessionId, memberId)) {
            throw new BusinessException(ErrorCode.SESSION_NOT_FOUND);
        }
        return verdictReportRepository.findBySessionIdOrderByIdAsc(sessionId).stream().map(VerdictReportDto::from).toList();
    }

    @Transactional(readOnly = true)
    public PageResponse<AdminVerdictReportDto> list(VerdictReportStatus status, int page, int size) {
        int safeSize = size <= 0 ? AdminMemberService.DEFAULT_PAGE_SIZE : Math.min(size, AdminMemberService.MAX_PAGE_SIZE);
        int safePage = PageResponse.safePage(page, safeSize);
        PageRequest pageable = PageRequest.of(safePage, safeSize);
        Page<VerdictReport> found = status == VerdictReportStatus.OPEN
                ? verdictReportRepository.findByTruthIsNullOrderByIdAsc(pageable)
                : verdictReportRepository.findByTruthIsNotNullOrderByReviewedAtDescIdDesc(pageable);
        return PageResponse.of(found.map(AdminVerdictReportDto::from).getContent(), safePage, safeSize, found.getTotalElements());
    }

    /** 다시 정하면 덮어쓴다. */
    @Transactional
    public void review(Long id, VerdictTruth truth, String adminEmail) {
        if (verdictReportRepository.review(id, truth, adminEmail, now()) == 0) {
            throw new BusinessException(ErrorCode.VERDICT_REPORT_NOT_FOUND);
        }
    }

    /** DATETIME 은 초 단위다. */
    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
    }
}
