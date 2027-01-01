package com.shadowfit.global.config;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * 기동 시 숫자 설정을 확인한다 — 말이 안 되는 값이면 기동을 거부한다(문서 50 §1-1).
 *
 * <p><b>왜 필요한가.</b> 좌표 보관 개월 수에 0 을 넣으면 지난달 좌표가, -1 을 넣으면 이번 달 좌표까지 지워진다.
 * 제한 시간이나 재시도 횟수가 0 이어도 서버는 그대로 뜨고 운동 중에야 드러난다. 배포 순간에 멈추게 한다.
 *
 * <p>틀린 값을 한 번에 모두 알려 준다 — 하나씩 고치며 여러 번 띄우지 않게. 설정에 없는 값은 코드 기본값을 쓰므로 건너뛴다.
 *
 * <p>최솟값은 «이보다 작으면 뜻이 없거나 위험한 값» 이다. 좋은 값인지는 판단하지 않는다. Claude 선택(사용자 미확정).
 */
@Component
public class SettingsStartupCheck implements InitializingBean {

    /** 설정 이름 → 최솟값. */
    private static final Map<String, Long> MINIMUMS = new LinkedHashMap<>();

    static {
        // 되돌릴 수 없는 삭제
        MINIMUMS.put("pose-data.partition.retention-buffer-months", 1L);
        MINIMUMS.put("pose-data.partition.lookahead-months", 1L);
        MINIMUMS.put("outbox.retention.sent-days", 1L);
        MINIMUMS.put("outbox.retention.failed-days", 1L);
        // 0 이면 운동 중인 세션이 바로 끝나거나, 운동 중 탈퇴를 막지 못한다
        MINIMUMS.put("exercise.session.timeout.idle-minutes", 1L);
        MINIMUMS.put("exercise.session.timeout.default-buffer-minutes", 0L);
        MINIMUMS.put("member.withdrawal.active-workout-idle-seconds", 1L);
        // 0 이면 신고가 처리되지 않거나 알림이 나가지 않는다
        MINIMUMS.put("moderation.auto-hide-threshold", 1L);
        MINIMUMS.put("outbox.publisher.batch-size", 1L);
        MINIMUMS.put("outbox.publisher.lock-timeout-seconds", 1L);
        MINIMUMS.put("outbox.publisher.max-retry", 1L);
        MINIMUMS.put("outbox.publisher.max-backoff-seconds", 1L);
        MINIMUMS.put("outbox.weekly-report.batch-size", 1L);
        MINIMUMS.put("outbox.weekly-report.lock-timeout-seconds", 1L);
        MINIMUMS.put("outbox.weekly-report.max-retry", 1L);
        MINIMUMS.put("outbox.weekly-report.max-backoff-seconds", 1L);
        MINIMUMS.put("outbox.push.batch-size", 1L);
        MINIMUMS.put("outbox.push.lock-timeout-seconds", 1L);
        MINIMUMS.put("outbox.push.max-retry", 1L);
        MINIMUMS.put("outbox.push.max-backoff-seconds", 1L);
        MINIMUMS.put("outbox.member-purge.batch-size", 1L);
        MINIMUMS.put("outbox.member-purge.lock-timeout-seconds", 1L);
        MINIMUMS.put("outbox.member-purge.max-retry", 1L);
        MINIMUMS.put("outbox.member-purge.max-backoff-seconds", 1L);
        MINIMUMS.put("llm.gemini.timeout-seconds", 1L);
        MINIMUMS.put("llm.budget.daily-calls", 1L);
        MINIMUMS.put("llm.budget.daily-cost-micro-usd", 1L);
        MINIMUMS.put("push.expo.timeout-seconds", 1L);
        // 0 이면 모두 막히거나(429) 토큰이 바로 만료된다
        MINIMUMS.put("security.rate-limit.window-seconds", 1L);
        MINIMUMS.put("security.rate-limit.ip-per-window", 1L);
        MINIMUMS.put("security.rate-limit.account-failures-per-window", 1L);
        MINIMUMS.put("security.rate-limit.max-keys", 1L);
        MINIMUMS.put("jwt.expiration_time", 1L);
        MINIMUMS.put("jwt.refresh_expiration_time", 1L);
        // 0 은 «안 함» 이라 허용한다
        MINIMUMS.put("shadowfit.pose.deadlock.max-retries", 0L);
        MINIMUMS.put("shadowfit.pose.deadlock.backoff-ms", 0L);
        MINIMUMS.put("pose-data.inject-delay-ms", 0L);
    }

    private final Environment environment;

    public SettingsStartupCheck(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void afterPropertiesSet() {
        List<String> problems = problems(key -> environment.getProperty(key, Long.class));
        if (!problems.isEmpty()) {
            throw new IllegalStateException("설정값이 잘못되어 서버를 띄우지 않는다:\n - " + String.join("\n - ", problems));
        }
    }

    /** 판정만 따로 — 서버를 띄우지 않고 시험할 수 있게. 설정에 없으면 {@code read} 가 null 을 준다. */
    static List<String> problems(Function<String, Long> read) {
        List<String> problems = new ArrayList<>();
        MINIMUMS.forEach((key, min) -> {
            Long value = read.apply(key);
            if (value != null && value < min) {
                problems.add(key + " 는 " + min + " 이상이어야 한다: " + value);
            }
        });

        Long access = read.apply("jwt.expiration_time");
        Long refresh = read.apply("jwt.refresh_expiration_time");
        if (access != null && refresh != null && refresh <= access) {
            problems.add("jwt.refresh_expiration_time(" + refresh + ") 는 jwt.expiration_time(" + access + ") 보다 길어야 한다");
        }

        // 한 번에 처리하는 호출 시간이 선점 시간의 절반을 넘으면 아직 처리 중인 것을 다른 발행기가 가져가
        // Gemini 를 두 번 부르거나 같은 푸시를 두 번 보낸다.
        checkLease(problems, read, "outbox.weekly-report", "llm.gemini.timeout-seconds");
        checkLease(problems, read, "outbox.push", "push.expo.timeout-seconds");
        return problems;
    }

    private static void checkLease(List<String> problems, Function<String, Long> read, String lane, String timeoutKey) {
        Long batch = read.apply(lane + ".batch-size");
        Long timeout = read.apply(timeoutKey);
        Long lease = read.apply(lane + ".lock-timeout-seconds");
        if (batch != null && timeout != null && lease != null && batch * timeout * 2 > lease) {
            problems.add(lane + ".batch-size(" + batch + ") × " + timeoutKey + "(" + timeout
                    + ") 는 " + lane + ".lock-timeout-seconds(" + lease + ") 의 절반 이하여야 한다");
        }
    }
}
