package com.shadowfit.service.exercise;

import com.shadowfit.dto.admin.AdminSessionDeliveryDto;
import com.shadowfit.dto.exercises.session.EndSessionRequestDto;
import com.shadowfit.global.observability.SessionMetrics;
import com.shadowfit.model.exercise.DeliveryResult;
import com.shadowfit.model.exercise.Session;
import com.shadowfit.model.exercise.SessionDelivery;
import com.shadowfit.repository.exercise.SessionDeliveryRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Set;

/** 한 세션의 프레임·회차가 어느 구간에서 빠졌는지 맞춰 본다(#1454). 결정: docs/decisions/session-delivery-counts.md */
@Slf4j
@Service
@RequiredArgsConstructor
public class SessionDeliveryService {

    static final int MAX_DAYS = 90;
    private static final int RECENT_LIMIT = 20;

    private final SessionDeliveryRepository repository;
    private final SessionMetrics sessionMetrics;
    private final Clock clock;

    /** 종료 요청에 실린 앱의 숫자. 세션 종료와 같은 트랜잭션에서 부른다. */
    @Transactional
    public void recordApp(Long sessionId, EndSessionRequestDto counts) {
        if (counts == null) {
            return;
        }
        if (!counts.usable()) {
            log.warn("세션 {} : 앱이 보낸 프레임 수가 맞지 않아 쓰지 않는다 - {}", sessionId, counts);
            return;
        }
        SessionDelivery delivery = findOrNew(sessionId);
        delivery.recordApp(counts.framesMade(), counts.framesDiscarded(), counts.framesUncertain());
        repository.save(delivery);
    }

    /** 세션이 완료되는 트랜잭션 안에서 한 번 부른다. */
    @Transactional
    public void compare(Session session, SessionDelivery.AiDeliveryCounts ai, int totalReps, Set<Integer> savedReps) {
        SessionDelivery delivery = findOrNew(session.getId());
        delivery.compare(ai, totalReps, savedReps, LocalDateTime.now(clock));
        repository.save(delivery);

        if (delivery.getResult() == DeliveryResult.LOST) {
            log.warn("세션 {} : 전달 중 빠졌다 - 잃은 프레임 {}, 빠진 회차 {} (센 횟수 {}, 저장된 회차 {})",
                    session.getId(), delivery.getFramesLost(), delivery.getLostReps(), totalReps, savedReps.size());
        }
        sessionMetrics.sessionDelivery(delivery.getResult());
    }

    @Transactional(readOnly = true)
    public AdminSessionDeliveryDto summary(int days) {
        int safeDays = Math.clamp(days, 1, MAX_DAYS);
        LocalDateTime since = LocalDateTime.now(clock).minusDays(safeDays);
        SessionDeliveryRepository.Summary s = repository.summarizeSince(since);
        return new AdminSessionDeliveryDto(safeDays, s.getOk(), s.getLost(), s.getUnknown(),
                s.getPhoneToAi(), s.getAiToBackend(), s.getBackendToDb(),
                repository.findByResultAndComparedAtGreaterThanEqualOrderByComparedAtDesc(
                                DeliveryResult.LOST, since, Limit.of(RECENT_LIMIT))
                        .stream().map(AdminSessionDeliveryDto.LostSession::from).toList());
    }

    private SessionDelivery findOrNew(Long sessionId) {
        return repository.findById(sessionId).orElseGet(() -> new SessionDelivery(sessionId));
    }
}
