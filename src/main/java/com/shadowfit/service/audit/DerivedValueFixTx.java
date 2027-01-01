package com.shadowfit.service.audit;

import com.shadowfit.dto.admin.DerivedValueDiffDto;
import com.shadowfit.dto.admin.DerivedValueDiffDto.DerivedValueField;
import com.shadowfit.model.audit.DerivedValueChange;
import com.shadowfit.model.exercise.Session;
import com.shadowfit.model.exercise.Status;
import com.shadowfit.repository.audit.DerivedValueChangeRepository;
import com.shadowfit.repository.exercise.SessionRepository;
import com.shadowfit.repository.exercise.SessionSetRepository;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.service.report.DailyLogService;
import com.shadowfit.service.report.llm.WeeklyReportStore;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * 하나씩 다시 계산해 바꾸고, 같은 트랜잭션에 기록을 남긴다 (#1410). 바꿀 것이 없으면 아무것도 쓰지 않는다 — 두 번 돌려도 같다.
 *
 * <p>미리 보기의 값을 받아 쓰지 않고 여기서 다시 구한다. 그 사이 세션이 지워지거나 새로 끝났을 수 있다.
 */
@Component
@RequiredArgsConstructor
class DerivedValueFixTx {

    private final SessionRepository sessionRepository;
    private final SessionSetRepository sessionSetRepository;
    private final MemberRepository memberRepository;
    private final SessionValueCheck sessionValueCheck;
    private final DailyLogCheck dailyLogCheck;
    private final DailyLogService dailyLogService;
    private final WeeklyReportStore weeklyReportStore;
    private final DerivedValueChangeRepository changeRepository;
    private final Clock clock;

    /** @return 바꿨으면 {@code true}. 이미 맞거나, 완료된 세션이 아니거나, 원본이 없으면 {@code false} */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean fixSession(Long sessionId, LocalDate rawSince, String admin) {
        Session session = sessionRepository.findById(sessionId).orElse(null);
        if (session == null || session.getStatus() != Status.COMPLETED || session.getStartTime().isBefore(rawSince.atStartOfDay())) {
            return false;
        }
        SessionValueCheck.Result result = sessionValueCheck.check(session);
        if (!result.differs()) {
            return false;
        }
        Long memberId = session.getMember().getId();
        LocalDate day = session.getStartTime().toLocalDate();
        if (result.sync() != null) {
            session.correctSyncStats(result.sync());
            sessionRepository.saveAndFlush(session); // 그 사이 다른 쪽이 바꿨으면 여기서 낙관적 락 예외 — 이 세션만 실패로 센다
        }
        record(admin, memberId, sessionId, null, result.fields());
        weeklyReportStore.discardForChangedDay(memberId, day); // 총평 문장에 평균 점수가 들어간다
        if (result.setsDiffer()) {
            sessionSetRepository.deleteBySessionId(sessionId); // 영속성 컨텍스트를 비우므로 마지막에 한다
            sessionSetRepository.saveAll(result.sets());
        }
        return true;
    }

    /** @return 바꿨으면 {@code true} */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean fixDailyLog(Long memberId, LocalDate day, String admin) {
        if (!memberRepository.existsById(memberId)) {
            return false;
        }
        List<DerivedValueDiffDto> before = dailyLogCheck.findOne(memberId, day);
        if (before.isEmpty()) {
            return false;
        }
        // 0 을 더해 그날 행을 만들거나 잠근다. 잠근 뒤에 다시 읽어야 그 사이 끝난 세션이 빠지지 않는다.
        dailyLogService.accumulateStats(memberId, day, 0, BigDecimal.ZERO);
        List<DerivedValueDiffDto> locked = dailyLogCheck.findOne(memberId, day);
        dailyLogService.recomputeStats(memberId, day);
        // 행이 없던 날의 합이 0 이면 방금 만든 행으로 이미 맞다 — 그때는 처음 본 차이(없음 → 0)를 남긴다.
        record(admin, memberId, null, day, (locked.isEmpty() ? before : locked).getFirst().fields());
        weeklyReportStore.discardForChangedDay(memberId, day);
        return true;
    }

    private void record(String admin, Long memberId, Long sessionId, LocalDate day, List<DerivedValueField> fields) {
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        changeRepository.saveAllAndFlush(fields.stream().map(f -> {
            boolean calories = f.name().equals("total_calories"); // 체중에서 나온 값 — 바뀐 사실만 남긴다
            return new DerivedValueChange(now, admin, memberId, sessionId, day, f.name(),
                    calories ? null : f.stored(), calories ? null : f.recomputed());
        }).toList());
    }
}
