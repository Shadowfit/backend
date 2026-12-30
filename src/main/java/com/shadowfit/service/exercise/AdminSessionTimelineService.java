package com.shadowfit.service.exercise;

import com.shadowfit.dto.admin.AdminSessionTimelineDto;
import com.shadowfit.dto.admin.AdminSessionTimelineDto.EndReason;
import com.shadowfit.dto.admin.AdminSessionTimelineDto.Event;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.model.exercise.RejectedAttemptReason;
import com.shadowfit.model.exercise.Session;
import com.shadowfit.model.exercise.Status;
import com.shadowfit.model.outbox.OutboxEvent;
import com.shadowfit.model.outbox.OutboxEventType;
import com.shadowfit.model.outbox.OutboxStatus;
import com.shadowfit.repository.exercise.RejectedAttemptRepository;
import com.shadowfit.repository.exercise.SessionRepository;
import com.shadowfit.repository.exercise.SessionSetRepository;
import com.shadowfit.repository.outbox.OutboxEventRepository;
import com.shadowfit.repository.report.ReportRepository;
import com.shadowfit.repository.verdict.VerdictReportRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 운동 한 건에 무슨 일이 있었는지 시간순으로 모은다(#1508). 문의에 답할 때 관리자가 본다.
 *
 * <p>새로 저장하는 것은 없다 — 이미 있는 행(세션·세트·미인정 시도·아웃박스·리포트·판정 신고)을 모으기만 한다. 그래서 남지 않은 것은
 * 지어내지 않고 {@code notRecorded} 에 적는다. 종료 이유는 AI 에 보낸 종료 통보(STOP_ANALYSIS)로 가리는데, 보낸 통보는
 * {@code outbox.retention.sent-days} 뒤 지워져 그 뒤에는 «모름» 이다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminSessionTimelineService {

    private final SessionRepository sessionRepository;
    private final SessionSetRepository setRepository;
    private final RejectedAttemptRepository rejectedAttemptRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final ReportRepository reportRepository;
    private final VerdictReportRepository verdictReportRepository;
    private final Clock clock;

    @Value("${outbox.retention.sent-days:7}")
    private long sentDays;

    @Transactional(readOnly = true)
    public AdminSessionTimelineDto timeline(Long sessionId, Long adminId) {
        Session s = sessionRepository.findSessionWithExerciseById(sessionId)
                .orElseThrow(() -> new BusinessException(ErrorCode.SESSION_NOT_FOUND));
        // 남의 운동 기록을 누가 봤는지 남긴다. 표가 아니라 로그라 로그 보관 기간까지만 남는다.
        log.info("관리자 운동 시간표 열람 — adminId={} sessionId={}", adminId, sessionId);

        List<OutboxEvent> outbox = outboxEventRepository
                .findByAggregateTypeAndAggregateIdOrderByIdAsc(OutboxEvent.AGGREGATE_TYPE_SESSION, sessionId);
        OutboxEvent stop = outbox.stream().filter(e -> e.getEventType() == OutboxEventType.STOP_ANALYSIS).findFirst().orElse(null);
        boolean outboxKept = s.getCreatedAt() != null
                && s.getCreatedAt().isAfter(LocalDateTime.now(clock).minusDays(sentDays));
        EndReason reason = endReason(s, stop, outboxKept);

        return new AdminSessionTimelineDto(s.getId(), s.getMember().getUsername(), s.getExercise().getName(), s.getStatus(),
                reason, s.getTotalReps() == null ? 0 : s.getTotalReps(), s.getMeasurementStatus(),
                events(s, outbox, reason), notRecorded(outboxKept));
    }

    /**
     * 종료 통보를 만든 쪽이 곧 종료 이유다: 타임아웃 스케줄러는 통보의 cid 가 {@code timeout-sweep} 으로 시작하고, 시작 실패
     * ({@code AnalysisRequestSender})는 종료 시각과 통보가 같은 때 생긴다. 나머지는 사용자가 누른 것이다({@code SessionService.endSession}).
     */
    static EndReason endReason(Session s, OutboxEvent stop, boolean outboxKept) {
        if (s.getStatus() == Status.IN_PROGRESS) {
            return s.getEndTime() == null ? EndReason.NOT_ENDED : EndReason.USER; // 결과를 기다리는 동안 상태는 그대로다
        }
        if (stop == null) {
            // 통보 없이 FAILED 가 되는 길은 AI 서버가 막혀 시작도 못 한 경우뿐이다. 통보가 지워질 만큼 오래됐으면 가릴 수 없다.
            return s.getStatus() == Status.FAILED && outboxKept ? EndReason.SERVER_ERROR : EndReason.UNKNOWN;
        }
        if (stop.getCorrelationId() != null && stop.getCorrelationId().startsWith(SessionTimeoutScheduler.CID_PREFIX)) {
            return EndReason.TIMEOUT;
        }
        boolean failedAtOnce = s.getStatus() == Status.FAILED && s.getLastActiveAt() == null && s.getEndTime() != null
                && Duration.between(s.getEndTime(), stop.getCreatedAt()).abs().toMillis() <= 1000;
        return failedAtOnce ? EndReason.SERVER_ERROR : EndReason.USER;
    }

    private List<Event> events(Session s, List<OutboxEvent> outbox, EndReason reason) {
        LocalDateTime start = s.getStartTime();
        List<Event> events = new ArrayList<>();
        events.add(new Event(start, "운동 시작", null));
        setRepository.findBySessionIdOrderBySetNo(s.getId()).forEach(set ->
                events.add(new Event(after(start, set.getEndedSec()), set.getSetNo() + "세트 끝", set.getReps() + "회")));
        rejectedAttemptRepository.findSummariesBySessionId(s.getId()).forEach(r ->
                events.add(new Event(after(start, r.timestampSec()), "인정하지 않은 시도", rejectText(r.reason()))));
        if (s.getLastActiveAt() != null) {
            events.add(new Event(s.getLastActiveAt(), "마지막으로 받은 동작 기록", null));
        }
        if (s.getEndTime() != null) {
            events.add(new Event(s.getEndTime(), "운동 끝", endText(reason)));
        }
        for (OutboxEvent e : outbox) {
            switch (e.getEventType()) {
                case STOP_ANALYSIS -> events.add(new Event(e.getCreatedAt(), "AI 서버에 종료를 알림", delivery(e)));
                case REATTACH_ANALYSIS -> events.add(new Event(e.getCreatedAt(), "AI 서버가 응답하지 않아 운동을 다시 연결", delivery(e)));
                case SESSION_COMPLETED -> events.add(new Event(e.getCreatedAt(), "모임에 완료 글 남기기", delivery(e)));
                default -> { }
            }
        }
        reportRepository.findBySessionId(s.getId()).ifPresent(r -> events.add(new Event(r.getCreatedAt(), "결과 저장", resultText(s, r.getCreatedAt()))));
        verdictReportRepository.findBySessionIdOrderByIdAsc(s.getId()).forEach(v ->
                events.add(new Event(v.getCreatedAt(), "회원이 판정 오류를 신고", (v.isRepCounted() ? "" : "인정하지 않은 시도 ") + v.getRepNo() + "회차")));

        events.removeIf(e -> e.at() == null);
        events.sort(Comparator.comparing(Event::at)); // 안정 정렬 — 같은 초면 넣은 순서
        return events;
    }

    private static LocalDateTime after(LocalDateTime start, Double sec) {
        return sec == null ? null : start.plus(Duration.ofMillis(Math.round(sec * 1000)));
    }

    private static String rejectText(RejectedAttemptReason reason) {
        return switch (reason) {
            case DEPTH_NOT_CONFIRMED -> "충분히 앉은 것이 확인되지 않음";
            case SPLIT_STANCE -> "두 발이 앞뒤로 벌어짐";
        };
    }

    private static String endText(EndReason reason) {
        return switch (reason) {
            case USER -> "사용자가 끝냄";
            case TIMEOUT -> "동작이 오지 않아 시간 초과로 끝남";
            case SERVER_ERROR -> "AI 서버와 연결되지 않아 끝남";
            case NOT_ENDED, UNKNOWN -> "이유는 기록 없음";
        };
    }

    private static String delivery(OutboxEvent e) {
        String tries = e.getRetryCount() > 0 ? " · 다시 보낸 횟수 " + e.getRetryCount() : "";
        String state = e.getStatus() == OutboxStatus.SENT ? "전달됨" : e.getStatus() == OutboxStatus.FAILED ? "전달 실패" : "보내는 중";
        return state + tries;
    }

    private static String resultText(Session s, LocalDateTime savedAt) {
        String text = s.isCompletedWithoutAi() ? "AI 요약 없이 저장된 동작 기록으로 만듦" : null;
        long late = s.getEndTime() == null || savedAt == null ? 0 : Duration.between(s.getEndTime(), savedAt).toSeconds();
        if (late < 60) {
            return text;
        }
        return (text == null ? "" : text + " · ") + "운동이 끝나고 " + late / 60 + "분 뒤";
    }

    private List<String> notRecorded(boolean outboxKept) {
        List<String> notes = new ArrayList<>();
        notes.add("휴대폰이 끊겼다가 다시 연결된 시각");
        if (!outboxKept) {
            notes.add(sentDays + "일이 지나 지워진 전달 기록(종료 이유 포함)");
        }
        return notes;
    }
}
