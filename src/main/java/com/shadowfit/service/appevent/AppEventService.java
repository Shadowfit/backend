package com.shadowfit.service.appevent;

import com.shadowfit.dto.appevent.AppEventBatchDto;
import com.shadowfit.dto.appevent.AppEventItemDto;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.model.appevent.AppEvent;
import com.shadowfit.model.appevent.AppEventName;
import com.shadowfit.model.member.Member;
import com.shadowfit.repository.appevent.AppEventRepository;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.service.member.ConsentService;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 앱 이벤트를 받는다 (#1452, docs/decisions/app-usage-events.md).
 *
 * <p>선택 동의한 회원의 것만 저장한다. 동의하지 않았으면 오류 없이 버린다 — 앱이 다시 보낼 이유가 없고, 동의를 막 거둔 앱에 남은
 * 묶음이 늦게 올 수도 있다. 한 건이 틀려도 나머지는 저장한다. 버린 수는 {@code shadowfit.app.events} 지표에 이유별로 남는다.
 */
@Service
@RequiredArgsConstructor
public class AppEventService {

    static final String METRIC = "shadowfit.app.events";
    /** 앱이 모아 두는 기간과 같다. 이보다 오래된 것은 이미 굳은 하루 개수를 바꾸게 되어 받지 않는다. */
    static final Duration MAX_AGE = Duration.ofDays(7);
    static final Duration MAX_CLOCK_AHEAD = Duration.ofMinutes(5);

    private static final Pattern UUID = Pattern.compile("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    private static final Pattern NUMBER = Pattern.compile("[1-9][0-9]{0,17}");
    private static final Pattern APP_VERSION = Pattern.compile("[0-9]{1,4}(\\.[0-9]{1,4}){0,3}");

    private final AppEventRepository eventRepository;
    private final MemberRepository memberRepository;
    private final ConsentService consentService;
    private final MeterRegistry registry;
    private final Clock clock;

    // 회원 행을 잠근다 — 동의 거두기(UsageConsentWithdrawalService)와 한 줄로 세워, 지운 직후에 다시 쌓이지 않게 한다.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void receive(Long memberId, AppEventBatchDto batch) {
        Member member = memberRepository.findByIdForUpdate(memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        List<AppEventItemDto> items = batch.events();
        if (!consentService.hasUsageConsent(memberId)) {
            count("no_consent", items.size());
            return;
        }
        if (batch.dropped() != null) {
            count("dropped_on_phone", batch.dropped());
        }

        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        List<AppEvent> valid = new ArrayList<>();
        for (AppEventItemDto item : items) {
            AppEvent event = item == null ? null : toEvent(member, item, now);
            if (event == null) {
                count("invalid", 1);
            } else if (event.getOccurredAt().isBefore(now.minus(MAX_AGE))) {
                count("too_old", 1);
            } else {
                valid.add(event);
            }
        }
        if (valid.isEmpty()) {
            return;
        }
        Set<String> seen = eventRepository.findStoredEventIds(memberId,
                valid.stream().map(AppEvent::getEventId).collect(Collectors.toSet()));
        List<AppEvent> fresh = valid.stream().filter(e -> seen.add(e.getEventId())).toList();
        eventRepository.saveAll(fresh);
        count("duplicate", valid.size() - fresh.size());
        count("stored", fresh.size());
    }

    /** 목록에 없는 이름이나 값이면 null. */
    private AppEvent toEvent(Member member, AppEventItemDto item, LocalDateTime now) {
        AppEventName name = AppEventName.fromWire(item.name());
        String eventId = uuid(item.eventId());
        String attemptId = uuid(item.attemptId());
        LocalDateTime occurredAt = parse(item.occurredAt());
        if (name == null || eventId == null || attemptId == null || occurredAt == null) {
            return null;
        }
        boolean valueOk = switch (name.kind()) {
            case NONE -> item.value() == null;
            case NUMBER -> item.value() != null && NUMBER.matcher(item.value()).matches();
            case CHOICE -> item.value() != null && name.choices().contains(item.value());
        };
        if (!valueOk || (item.detail() != null && !name.details().contains(item.detail()))) {
            return null;
        }
        boolean number = name.kind() == AppEventName.ValueKind.NUMBER;
        // 앱 버전은 단계를 세는 데 쓰지 않는다. 형식이 다르면 이벤트는 두고 버전만 비운다.
        String version = item.appVersion() != null && APP_VERSION.matcher(item.appVersion()).matches() ? item.appVersion() : null;
        return AppEvent.builder()
                .member(member).eventId(eventId).attemptId(attemptId).name(name.wireName())
                .choice(number ? null : item.value())
                .detail(item.detail())
                .refId(number ? Long.valueOf(item.value()) : null)
                .occurredAt(occurredAt.isAfter(now.plus(MAX_CLOCK_AHEAD)) ? now : occurredAt)
                .receivedAt(now).appVersion(version)
                .build();
    }

    private static String uuid(String raw) {
        if (raw == null) {
            return null;
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        return UUID.matcher(lower).matches() ? lower : null;
    }

    private LocalDateTime parse(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return LocalDateTime.ofInstant(Instant.parse(raw), clock.getZone()).truncatedTo(ChronoUnit.SECONDS);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private void count(String result, int n) {
        if (n > 0) {
            registry.counter(METRIC, "result", result).increment(n);
        }
    }
}
