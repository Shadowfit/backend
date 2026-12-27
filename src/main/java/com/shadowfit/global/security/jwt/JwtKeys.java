package com.shadowfit.global.security.jwt;

import io.jsonwebtoken.security.Keys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;

/**
 * 서명에 쓰는 키 하나와, 키를 바꾸는 동안만 함께 받는 보조 키 하나.
 *
 * <p>보조 키 자리에는 옛 키뿐 아니라 <b>아직 서명에 쓰지 않는 새 키</b>도 온다. 배포 중에는 옛 설정과 새 설정의 서버가
 * 함께 떠 있어, 새 키로 서명하기 전에 모든 서버가 새 키를 받을 수 있어야 한다. 절차는 docs/19-deployment.md §2.2.
 *
 * <p>보조 키에는 끝나는 시각이 반드시 있어야 한다. 없으면 치우는 것을 잊었을 때 옛 키로 만든 토큰이 계속 통한다.
 */
@Slf4j
@Component
public class JwtKeys {

    private final SecretKey signing;
    private final SecretKey secondary; // 없으면 null
    private final Instant secondaryUntil;
    private final Clock clock;

    public JwtKeys(@Value("${jwt.secret}") String secret,
                   @Value("${jwt.secondary_secret:}") String secondarySecret,
                   @Value("${jwt.secondary_secret_until:}") String secondaryUntil,
                   Clock clock) {
        this.signing = toKey(secret);
        this.clock = clock;
        if (secondarySecret.isBlank()) {
            this.secondary = null;
            this.secondaryUntil = null;
            return;
        }
        this.secondary = toKey(secondarySecret);
        this.secondaryUntil = parseUntil(secondaryUntil);
        log.info("JWT 보조 키를 {} 까지 함께 받는다", this.secondaryUntil);
    }

    public SecretKey signing() {
        return signing;
    }

    /** 검증할 때 차례로 맞춰 볼 키. 서명 키가 먼저다. */
    public List<SecretKey> accepted() {
        return secondary != null && clock.instant().isBefore(secondaryUntil)
                ? List.of(signing, secondary)
                : List.of(signing);
    }

    private static SecretKey toKey(String secret) {
        return Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }

    private static Instant parseUntil(String until) {
        try {
            return OffsetDateTime.parse(until.trim()).toInstant();
        } catch (DateTimeParseException e) {
            throw new IllegalStateException(
                    "JWT_SECONDARY_SECRET 을 넣으면 JWT_SECONDARY_SECRET_UNTIL 도 2027-01-10T00:00:00Z 형식으로 넣어야 한다");
        }
    }
}
