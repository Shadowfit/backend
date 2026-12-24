package com.shadowfit.global.security.ratelimit;

import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.global.error.RateLimitExceededException;
import org.springframework.stereotype.Component;

import java.util.Locale;

/**
 * 재설정 메일을 이메일 주소 하나가 얼마나 자주 받을 수 있나(문서 41). 남의 메일함을 채우는 것과, 코드를 계속 새로 받아
 * 시도 횟수를 늘리는 것을 막는다. IP 쪽은 {@link AuthRateLimitFilter} 가 본다.
 *
 * <p>가입하지 않은 주소도 똑같이 센다 — 다르면 그 차이로 가입 여부가 드러난다. 인스턴스 메모리라 재시작하면 0부터다.
 *
 * <p>Claude 선택(사용자 미확정): 60초에 1번(앱의 «다시 받기» 대기와 같은 값), 하루 10번. 코드 하나에 5번까지라 하루에
 * 50번 찍을 수 있고, 6자리를 맞힐 확률은 하루 0.005% 다. 하루 한도를 다 쓰면 본인도 그날은 못 받는다.
 */
@Component
public class PasswordResetLimiter {

    static final int COOLDOWN_SECONDS = 60;
    static final int DAY_SECONDS = 24 * 60 * 60;
    static final int PER_DAY = 10;

    private final AuthRateLimitProperties properties;
    private final FixedWindowCounter cooldown;
    private final FixedWindowCounter daily;

    public PasswordResetLimiter(AuthRateLimitProperties properties) {
        this.properties = properties;
        this.cooldown = new FixedWindowCounter(COOLDOWN_SECONDS, properties.getMaxKeys());
        this.daily = new FixedWindowCounter(DAY_SECONDS, properties.getMaxKeys());
    }

    public void acquireOrThrow(String email) {
        if (!properties.isEnabled()) {
            return;
        }
        String key = email.trim().toLowerCase(Locale.ROOT);
        if (!cooldown.tryAcquire(key, 1)) {
            throw new RateLimitExceededException(ErrorCode.TOO_MANY_AUTH_REQUESTS, COOLDOWN_SECONDS);
        }
        if (!daily.tryAcquire(key, PER_DAY)) {
            throw new RateLimitExceededException(ErrorCode.TOO_MANY_AUTH_REQUESTS, DAY_SECONDS);
        }
    }
}
