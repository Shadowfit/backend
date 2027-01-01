package com.shadowfit.service.audit;

import com.shadowfit.dto.admin.DailyLogAuditDto;
import com.shadowfit.dto.admin.DailyLogFixRequestDto;
import com.shadowfit.dto.admin.DerivedValueDiffDto;
import com.shadowfit.dto.admin.DerivedValueFixResultDto;
import com.shadowfit.dto.admin.SessionValueAuditDto;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.model.exercise.Session;
import com.shadowfit.repository.exercise.SessionRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Predicate;

/**
 * 저장해 둔 합계값을 원본과 대조하고, 관리자가 고른 것만 다시 계산한다 (#1410, docs/52-derived-values.md).
 *
 * <p>스스로 고치지 않는다. 매일 세는 것은 {@link DerivedValueMonitor}, 고치는 것은 관리자 요청뿐이다.
 * 하나마다 트랜잭션을 따로 열어, 도중에 멈춰도 끝난 것은 남고 다시 실행하면 나머지만 바뀐다.
 */
@Slf4j
@Service
public class DerivedValueAuditService {

    static final int MAX_LIMIT = 100;
    private static final int MAX_DAYS = 92;

    private final SessionRepository sessionRepository;
    private final SessionValueCheck sessionValueCheck;
    private final DailyLogCheck dailyLogCheck;
    private final DerivedValueFixTx fixTx;
    private final Clock clock;
    /** PoseDataPartitionScheduler 와 같은 설정 — 이보다 오래된 달의 좌표는 지워진다. */
    private final int retentionBufferMonths;

    public DerivedValueAuditService(SessionRepository sessionRepository, SessionValueCheck sessionValueCheck,
                                    DailyLogCheck dailyLogCheck, DerivedValueFixTx fixTx, Clock clock,
                                    @Value("${pose-data.partition.retention-buffer-months:1}") int retentionBufferMonths) {
        this.sessionRepository = sessionRepository;
        this.sessionValueCheck = sessionValueCheck;
        this.dailyLogCheck = dailyLogCheck;
        this.fixTx = fixTx;
        this.clock = clock;
        this.retentionBufferMonths = retentionBufferMonths;
    }

    @Transactional(readOnly = true)
    public SessionValueAuditDto auditSessions(long afterId, int limit) {
        return auditSessions(rawSince(), afterId, Math.clamp(limit, 1, MAX_LIMIT));
    }

    @Transactional(readOnly = true)
    public SessionValueAuditDto auditSessions(LocalDate since, long afterId, int limit) {
        List<Session> sessions = sessionRepository.findCompletedSince(since.atStartOfDay(), afterId, Limit.of(limit));
        List<DerivedValueDiffDto> diffs = new ArrayList<>();
        int uncheckable = 0;
        for (Session s : sessions) {
            SessionValueCheck.Result r = sessionValueCheck.check(s);
            if (!r.checkable()) {
                uncheckable++;
            } else if (r.differs()) {
                diffs.add(new DerivedValueDiffDto(s.getMember().getId(), s.getId(), null, r.fields()));
            }
        }
        Long next = sessions.size() < limit ? null : sessions.getLast().getId();
        return new SessionValueAuditDto(since, sessions.size(), uncheckable, diffs, next);
    }

    /** {@code from} 부터 {@code to} 까지(둘 다 포함). */
    @Transactional(readOnly = true)
    public DailyLogAuditDto auditDailyLogs(LocalDate from, LocalDate to) {
        if (to.isBefore(from) || ChronoUnit.DAYS.between(from, to) >= MAX_DAYS) {
            throw new BusinessException(ErrorCode.INVALID_INPUT_VALUE);
        }
        List<DerivedValueDiffDto> found = dailyLogCheck.find(from, to.plusDays(1), MAX_LIMIT + 1);
        boolean more = found.size() > MAX_LIMIT;
        return new DailyLogAuditDto(more ? found.subList(0, MAX_LIMIT) : found, more);
    }

    public DerivedValueFixResultDto fixSessions(List<Long> sessionIds, String admin) {
        LocalDate since = rawSince();
        return fixEach("세션", sessionIds, id -> fixTx.fixSession(id, since, admin));
    }

    public DerivedValueFixResultDto fixDailyLogs(List<DailyLogFixRequestDto.DailyLogKey> days, String admin) {
        return fixEach("일지", days, d -> fixTx.fixDailyLog(d.memberId(), d.logDate(), admin));
    }

    private static <T> DerivedValueFixResultDto fixEach(String what, List<T> items, Predicate<T> fix) {
        int changed = 0;
        int unchanged = 0;
        int failed = 0;
        for (T item : new LinkedHashSet<>(items)) {
            try {
                if (fix.test(item)) {
                    changed++;
                } else {
                    unchanged++;
                }
            } catch (RuntimeException e) {
                log.error("합계값 다시 계산 실패 — {} {}", what, item, e);
                failed++;
            }
        }
        // 누가: derived_value_changes 행과 MDC actor. 이메일은 로그에 안 남긴다
        log.warn("관리자 합계값 다시 계산 — {} 바꿈 {}, 그대로 {}, 실패 {}", what, changed, unchanged, failed);
        return new DerivedValueFixResultDto(changed, unchanged, failed);
    }

    private LocalDate rawSince() {
        return LocalDate.now(clock).withDayOfMonth(1).minusMonths(retentionBufferMonths);
    }
}
