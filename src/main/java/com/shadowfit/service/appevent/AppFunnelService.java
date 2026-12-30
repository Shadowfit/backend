package com.shadowfit.service.appevent;

import com.shadowfit.dto.admin.AdminExerciseFunnelDto;
import com.shadowfit.global.observability.DailyJob;
import com.shadowfit.global.observability.JobRunRecorder;
import com.shadowfit.model.appevent.AppFunnelDaily;
import com.shadowfit.model.appevent.AppFunnelStage;
import com.shadowfit.repository.appevent.AppEventRepository;
import com.shadowfit.repository.appevent.AppFunnelDailyRepository;
import com.shadowfit.service.member.ConsentService;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 운동 화면에서 멈춘 단계를 하루 개수로 굳히고, 90일이 지난 원본을 지운다 (#1452).
 *
 * <p>앱은 최대 7일 뒤에도 보낼 수 있어 최근 {@link #OPEN_DAYS} 일은 매일 다시 센다. 그보다 앞은 바뀌지 않는다. 관리자 화면은
 * 최근 날을 원본에서 바로 세고 그 앞은 굳힌 개수를 읽는다.
 */
@Slf4j
@Service
public class AppFunnelService {

    /** 7일 전 낮에 생긴 이벤트가 오늘 새벽 작업 뒤에 와도 다음 작업이 세도록 하루를 더 둔다. */
    static final int OPEN_DAYS = 8;
    private static final int DELETE_BATCH = 500;

    private final AppFunnelCounter counter;
    private final AppFunnelDailyRepository dailyRepository;
    private final AppEventRepository eventRepository;
    private final ConsentService consentService;
    private final JobRunRecorder jobRuns;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final int retentionDays;

    public AppFunnelService(AppFunnelCounter counter, AppFunnelDailyRepository dailyRepository, AppEventRepository eventRepository,
                            ConsentService consentService, JobRunRecorder jobRuns, PlatformTransactionManager txManager, Clock clock,
                            /* 2026-12-30 사용자 결정. 처리방침에도 90일로 적혀 있어 함께 고쳐야 한다. */
                            @Value("${app-events.retention-days:90}") int retentionDays) {
        if (retentionDays <= OPEN_DAYS) {
            throw new IllegalArgumentException("app-events.retention-days 는 " + OPEN_DAYS + "보다 커야 한다: " + retentionDays);
        }
        this.counter = counter;
        this.dailyRepository = dailyRepository;
        this.eventRepository = eventRepository;
        this.consentService = consentService;
        this.jobRuns = jobRuns;
        this.tx = new TransactionTemplate(txManager);
        this.clock = clock;
        this.retentionDays = retentionDays;
    }

    @Scheduled(cron = DailyJob.Cron.APP_FUNNEL)
    @SchedulerLock(name = "appFunnel", lockAtMostFor = "PT30M", lockAtLeastFor = "PT1M")
    public void daily() {
        jobRuns.record(DailyJob.APP_FUNNEL, this::settleAndClean);
    }

    /** @return 지운 원본 수 */
    public int settleAndClean() {
        LocalDate today = LocalDate.now(clock);
        LocalDate oldest = today.minusDays(retentionDays);
        settle(oldest, today);
        // 세지 못했으면 위에서 예외가 나가 여기까지 오지 않는다 — 세기 전에 지우는 일은 없다.
        int deleted = 0;
        while (true) {
            Integer n = tx.execute(s -> {
                List<Long> ids = eventRepository.findIdsBefore(oldest.atStartOfDay(), Limit.of(DELETE_BATCH));
                return ids.isEmpty() ? 0 : eventRepository.deleteByIds(ids);
            });
            if (n == null || n == 0) {
                break;
            }
            deleted += n;
        }
        if (deleted > 0) {
            log.info("앱 이벤트 원본 {}건 삭제({}일 지남)", deleted, retentionDays);
        }
        return deleted;
    }

    private void settle(LocalDate oldest, LocalDate today) {
        tx.executeWithoutResult(s -> {
            LocalDate last = dailyRepository.findLastDay();
            // 작업이 며칠 멈췄으면 마지막으로 센 날 다음부터 메운다.
            LocalDate from = today.minusDays(OPEN_DAYS);
            if (last == null) {
                from = oldest;
            } else if (last.plusDays(1).isBefore(from)) {
                from = last.plusDays(1).isBefore(oldest) ? oldest : last.plusDays(1);
            }
            LocalDate to = today.minusDays(1);
            Map<LocalDate, Map<AppFunnelStage, Long>> counted = counter.count(from, to);
            dailyRepository.deleteBetween(from, to);
            counted.forEach((day, stages) -> stages.forEach((stage, n) ->
                    dailyRepository.save(new AppFunnelDaily(day, stage, Math.toIntExact(n)))));
        });
    }

    /** 최근 {@code days} 일(오늘 포함)의 합계. 단계는 0 도 채워 순서대로 돌려준다. */
    public AdminExerciseFunnelDto funnel(int days) {
        LocalDate today = LocalDate.now(clock);
        LocalDate from = today.minusDays(Math.clamp(days, 1, 365) - 1L);
        LocalDate liveFrom = today.minusDays(OPEN_DAYS);
        Map<AppFunnelStage, Long> sum = new EnumMap<>(AppFunnelStage.class);
        if (from.isBefore(liveFrom)) {
            dailyRepository.findAllByCountedOnBetween(from, liveFrom.minusDays(1))
                    .forEach(d -> sum.merge(d.getStage(), (long) d.getAttempts(), Long::sum));
        }
        counter.count(from.isAfter(liveFrom) ? from : liveFrom, today).values()
                .forEach(stages -> stages.forEach((stage, n) -> sum.merge(stage, n, Long::sum)));
        return new AdminExerciseFunnelDto(from, today, consentService.countUsageConsents(),
                Arrays.stream(AppFunnelStage.values())
                        .map(s -> new AdminExerciseFunnelDto.StageCount(s, sum.getOrDefault(s, 0L))).toList());
    }
}
