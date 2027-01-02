package com.shadowfit.service.member;

import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.observability.DailyJob;
import com.shadowfit.global.observability.JobRunRecorder;
import com.shadowfit.repository.member.MemberErasureRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 백업 복원으로 <b>되살아난 탈퇴 회원</b>을 다시 지운다 ({@code docs/decisions/erasure-survives-restore.md}).
 *
 * <p>복원 순서: 덤프를 붓는다 → S3 의 파기 기록을 {@code member_erasures} 에 붓는다({@code mysql-restore.sh --erasures}) →
 * 백엔드 기동. 기동 직후 이 서비스가 «파기 기록이 있는데 회원 행이 있는» 사람을 찾아 사용자 탈퇴와 <b>같은 길</b>
 * ({@link MemberService#deleteAccount})로 지운다 — 그룹 정리·좌표·사진·outbox 까지. 평소에는 찾을 사람이 없어 조회 한 번으로 끝난다.
 *
 * <p>같은 id 라도 가입 시각이 다르면 다른 사람이다 — 복원하면 AUTO_INCREMENT 가 되돌아가 새 가입자가 그 id 를 받을 수 있다.
 * 그런 회원은 지우지 않고 경고만 남긴다.
 *
 * <p>운동 중(W010)이라 못 지운 회원은 다음 실행(매일)에서 다시 한다 — 세션 타임아웃이 먼저 세션을 닫는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ErasureReplayService {

    /**
     * 파기 기록 보관 기간. 이보다 오래된 백업이 없어야 한다 — S3 덤프 30일(backup_retention_days)·binlog 30일 + 여유.
     * 2026-12-17 사용자 확정: 40일 — 가장 오래 남는 백업(30일)보다 길게, 기록 자체도 오래 쥐지 않게.
     * 손으로 만든 EBS 스냅숏이 이보다 오래 남아 있으면 그 스냅숏에서 복원할 때 이 기록이 없다(문서 §5).
     */
    static final int RETENTION_DAYS = 40;

    private final MemberErasureRepository erasureRepository;
    private final MemberService memberService;
    private final Clock clock;
    private final JobRunRecorder jobRuns;

    /** 기동 직후 한 번 — 복원 직후 바로 지우는 것이 이 서비스의 본래 목적이다. */
    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        replay();
    }

    /** 매일 — 기동 때 운동 중이라 못 지운 사람을 다시 보고, 보관 기간이 지난 기록을 지운다. */
    @Scheduled(cron = DailyJob.Cron.ERASURE_REPLAY)
    @SchedulerLock(name = "erasureReplay", lockAtMostFor = "PT30M", lockAtLeastFor = "PT1M")
    public void daily() {
        jobRuns.record(DailyJob.ERASURE_REPLAY, () -> replay() + purgeOldRecords());
    }

    /** @return 다시 지운 회원 수 */
    public int replay() {
        List<String> emails = erasureRepository.findResurrectedEmails();
        long reused = erasureRepository.countIdReusedByOthers();
        if (reused > 0) {
            log.warn("파기 기록과 id 는 같지만 가입 시각이 다른 회원 {}명 — 다른 사람으로 보고 지우지 않는다", reused);
        }
        if (emails.isEmpty()) {
            return 0;
        }
        log.warn("복원으로 되살아난 탈퇴 회원 {}명 — 다시 지운다", emails.size());
        int done = 0;
        for (String email : emails) {
            try {
                if (memberService.eraseResurrected(email)) {
                    done++;
                } else {
                    log.warn("재삭제 건너뜀 — 목록을 읽은 뒤 같은 이메일로 새로 가입한 회원이다");
                }
            } catch (BusinessException e) {
                // 회원 이메일은 로그에 남기지 않는다(파기 대상이다). 다음 실행에서 다시 한다.
                log.warn("되살아난 탈퇴 회원 재삭제 보류({}) — 다음 실행에서 다시 한다", e.getErrorCode());
            } catch (RuntimeException e) {
                // 한 사람의 예상 못 한 실패가 나머지의 파기를 막지 않게 한다. 기동 때 밖으로 나가면 앱도 못 뜬다.
                // 예외 문구에 이메일이 섞일 수 있어 종류만 남긴다.
                log.error("되살아난 탈퇴 회원 재삭제 실패({}) — 다음 실행에서 다시 한다", e.getClass().getSimpleName());
            }
        }
        log.warn("되살아난 탈퇴 회원 재삭제 — {}/{}명", done, emails.size());
        return done;
    }

    public int purgeOldRecords() {
        int n = erasureRepository.deleteOlderThan(LocalDateTime.now(clock).minusDays(RETENTION_DAYS));
        if (n > 0) {
            log.info("보관 기간({}일)이 지난 파기 기록 {}건 삭제", RETENTION_DAYS, n);
        }
        return n;
    }
}
