package com.shadowfit.service.member;

import com.shadowfit.global.observability.DailyJob;
import com.shadowfit.global.observability.JobRunRecorder;
import com.shadowfit.repository.member.HealthConsentWithdrawalRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 건강정보 동의를 거둔 회원에게 건강정보가 다시 생겼으면 지운다(#1512). 백업을 되돌리면 거두기 전의 키·몸무게가 돌아온다 —
 * 복원할 때 S3 의 철회 기록을 다시 붓고({@code mysql-restore.sh --health-withdrawals}) 백엔드가 기동하며 지운다. {@link ErasureReplayService} 와 같은 구조다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class HealthWithdrawalReplayService {

    private final HealthConsentWithdrawalRepository withdrawalRepository;
    private final HealthConsentWithdrawalService withdrawalService;
    private final JobRunRecorder jobRuns;

    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        replay();
    }

    @Scheduled(cron = DailyJob.Cron.HEALTH_WITHDRAWAL_REPLAY)
    @SchedulerLock(name = "healthWithdrawalReplay", lockAtMostFor = "PT30M", lockAtLeastFor = "PT1M")
    public void daily() {
        jobRuns.record(DailyJob.HEALTH_WITHDRAWAL_REPLAY, this::replay);
    }

    /** @return 다시 지운 회원 수 */
    public int replay() {
        List<Long> memberIds = withdrawalRepository.findMembersWithLeftovers();
        int done = 0;
        for (Long id : memberIds) {
            try {
                withdrawalService.eraseLeftovers(id);
                done++;
            } catch (RuntimeException e) {
                // 한 사람의 실패가 나머지를 막지 않게 한다. 기동 때 밖으로 나가면 앱도 못 뜬다.
                log.error("건강정보 재삭제 실패({}) — 다음 실행에서 다시 한다", e.getClass().getSimpleName());
            }
        }
        if (!memberIds.isEmpty()) {
            log.warn("동의를 거둔 회원의 건강정보 재삭제 — {}/{}명", done, memberIds.size());
        }
        return done;
    }
}
