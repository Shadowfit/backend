package com.shadowfit.service.report.llm;

import com.shadowfit.global.observability.CorrelationIds;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.outbox.OutboxEvent;
import com.shadowfit.model.report.WeeklyReport;
import com.shadowfit.repository.outbox.OutboxEventRepository;
import com.shadowfit.repository.report.WeeklyReportRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import java.time.Clock;

/**
 * {@code weekly_reports} 행의 트랜잭션 경계 — 생성 요청(행 + 아웃박스 한 트랜잭션)과 종료 기록.
 * 별도 빈인 이유는 {@code OutboxEventStore} 와 같다(#175 자기호출 프록시 우회).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WeeklyReportStore {

    private final WeeklyReportRepository weeklyReportRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final Clock clock; // «지금» 의 기준 — ClockConfig 빈(#640)

    /**
     * PENDING 행 INSERT + 아웃박스 {@code GENERATE_WEEKLY_REPORT} — 한 트랜잭션. 유니크 충돌은 호출자가 잡아
     * 기존 행을 읽는다(같은 주를 두 요청이 동시에 처음 열었을 때 — 한쪽만 이긴다).
     *
     * <p>REQUIRES_NEW 인 이유: 호출자(조회)는 readOnly 트랜잭션일 수 있고, 충돌로 롤백돼도 조회 자체는 살아야 한다.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public WeeklyReport requestGeneration(Member member, LocalDate periodStart) {
        WeeklyReport saved = weeklyReportRepository.saveAndFlush(WeeklyReport.pending(member, periodStart));
        outboxEventRepository.save(OutboxEvent.generateWeeklyReport(saved.getId(), CorrelationIds.current()));
        return saved;
    }

    /**
     * 끝난 주의 재료가 바뀌었다(세션 삭제, 자정을 넘겨 끝난 세션의 완료) — 그 주와 다음 주의 총평을 지운다. 다음 주도 지우는 이유는
     * 문장에 «지난주와 비교» 가 들어가기 때문이다. 안 지우면 화면 숫자는 바뀌는데 문장은 옛 숫자로 남는다(2026-12-27).
     *
     * <p>고치지 않고 <b>지우는</b> 이유: 지금 옛 숫자로 생성 중인 것도 id 가 사라져 저장되지 않는다(조건부 UPDATE 0행).
     * 호출자의 트랜잭션에서 돈다 — 세션 변경과 함께 커밋되거나 함께 취소된다. 아직 안 끝난 주에는 총평이 없어 건너뛴다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void discardForChangedDay(Long memberId, LocalDate day) {
        LocalDate today = LocalDate.now(clock);
        LocalDate start = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        List<LocalDate> ended = Stream.of(start, start.plusWeeks(1))
                .filter(s -> !s.plusWeeks(1).isAfter(today)).toList();
        if (!ended.isEmpty()) {
            weeklyReportRepository.deleteByMemberIdAndPeriodStartIn(memberId, ended);
        }
    }

    @Transactional(readOnly = true)
    public Optional<WeeklyReport> find(Long memberId, LocalDate periodStart) {
        return weeklyReportRepository.findByMemberIdAndPeriodStart(memberId, periodStart);
    }

    @Transactional(readOnly = true)
    public Optional<WeeklyReport> findById(Long id) {
        return weeklyReportRepository.findById(id);
    }

    /**
     * @return 실제로 바뀌었나 — 이미 종료 상태(또는 행 없음)면 false. 조건부 UPDATE 라 두 발행기가 같은 PENDING 행을
     *         동시에 끝내려 해도 하나만 이긴다({@code WeeklyReportRepository} 주석). 진 쪽은 재배달로 보고 흡수한다.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean completeWithLlm(Long id, String summary, String citedMetricsJson, String model, String promptVersion) {
        return weeklyReportRepository.completeWithLlmIfPending(id, summary, citedMetricsJson, model, promptVersion,
                LocalDateTime.now(clock)) > 0;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean fallBack(Long id, String reason, String model, String promptVersion) {
        return weeklyReportRepository.fallBackIfPending(id, reason, model, promptVersion, LocalDateTime.now(clock)) > 0;
    }
}
