package com.shadowfit.service.admin;

import com.shadowfit.dto.admin.AdminOutboxFailedDto;
import com.shadowfit.dto.common.PageResponse;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.model.outbox.OutboxEvent;
import com.shadowfit.model.outbox.OutboxEventType;
import com.shadowfit.repository.outbox.OutboxEventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.Set;

/**
 * 실패한 아웃박스 — 관리자 목록·재전송 (문서 38 D2, 2026-12-02 결정: 관리자 화면 + 재전송).
 *
 * <p><b>재전송에서 빼는 것: 주간 리포트 생성({@code GENERATE_WEEKLY_REPORT}).</b> 그 차선은 포기할 때 리포트를
 * 템플릿 리포트로 바꿔 둔다({@code WeeklyReportOutboxPublisher.onGivenUp}). 다시 보내면 이미 끝난 리포트를 또 만들려 해
 * 상태가 꼬인다. 나머지(분석 종료·재부착·푸시·완료 피드·탈퇴 정리)는 받는 쪽이 멱등이라 다시 보내도 안전하다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminOutboxService {

    static final Set<OutboxEventType> REQUEUEABLE = EnumSet.complementOf(EnumSet.of(OutboxEventType.GENERATE_WEEKLY_REPORT));

    private final OutboxEventRepository outboxRepository;
    private final Clock clock;

    @Transactional(readOnly = true)
    public PageResponse<AdminOutboxFailedDto> listFailed(OutboxEventType type, int page, int size) {
        int safeSize = Math.min(Math.max(size, 1), 100);
        Page<OutboxEvent> result = outboxRepository.findFailed(type, EnumSet.allOf(OutboxEventType.class), PageRequest.of(PageResponse.safePage(page, safeSize), safeSize));
        return PageResponse.of(
                result.getContent().stream().map(e -> AdminOutboxFailedDto.of(e, REQUEUEABLE.contains(e.getEventType()))).toList(),
                result.getNumber(), safeSize, result.getTotalElements());
    }

    /**
     * FAILED 한 건을 다시 보낸다 — PENDING 으로 되돌리면 발행기가 다음 tick 에 집는다.
     *
     * @throws BusinessException 없으면 {@code OUTBOX_EVENT_NOT_FOUND}, FAILED 가 아니거나(이미 다시 보냄·동시에 누름) 재전송 대상이 아닌 종류면
     *                           {@code OUTBOX_NOT_REQUEUEABLE}
     */
    @Transactional
    public void requeue(Long id, String adminEmail) {
        int updated = outboxRepository.requeueFailed(id, REQUEUEABLE, LocalDateTime.now(clock), adminEmail);
        if (updated == 0) {
            if (!outboxRepository.existsById(id)) {
                throw new BusinessException(ErrorCode.OUTBOX_EVENT_NOT_FOUND);
            }
            throw new BusinessException(ErrorCode.OUTBOX_NOT_REQUEUEABLE);
        }
        log.warn("관리자 아웃박스 재전송 — id: {}", id); // 누가: MDC actor(member_id)와 outbox 행. 이메일은 로그에 안 남긴다
    }
}
