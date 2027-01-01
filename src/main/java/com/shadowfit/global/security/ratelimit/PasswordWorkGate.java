package com.shadowfit.global.security.ratelimit;

import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.global.error.RateLimitExceededException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * 비밀번호를 계산하는 일을 <b>서버 전체에서 동시에 몇 개까지</b> 할지 정한다 (#1360).
 *
 * <p>BCrypt 는 일부러 CPU 를 많이 쓰고, 로그인은 DB 연결을 쥔 채 그 계산을 한다. 여러 IP 에서 로그인이 몰리면 IP 마다 거는
 * 한도({@link AuthRateLimitFilter})로는 막지 못하고, 로그인들이 DB 연결을 모두 차지해 운동 저장과 조회가 기다린다.
 * 측정: loadtest/results/login-burst-2027-01-01
 *
 * <p>🔴 <b>컨트롤러에서 부른다.</b> 요청 본문을 다 받은 뒤이고 트랜잭션(DB 연결)을 시작하기 전인 자리는 거기뿐이다.
 * 서블릿 필터에 두면 본문을 천천히 보내는 연결 몇 개가 자리를 모두 쥐어 모든 사람의 로그인이 막힌다.
 */
@Slf4j
@Component
public class PasswordWorkGate {

    private final Semaphore slots;
    private final int maxWaiting;
    private final long waitMs;

    public PasswordWorkGate(@Value("${security.password-gate.permits:2}") int permits,
                            @Value("${security.password-gate.max-waiting:40}") int maxWaiting,
                            @Value("${security.password-gate.wait-ms:3000}") long waitMs) {
        this.slots = permits > 0 ? new Semaphore(permits, true) : null;
        this.maxWaiting = maxWaiting;
        this.waitMs = waitMs;
    }

    /** 자리가 나면 {@code work} 를 하고, 기다려도 안 나면 429 로 끝낸다. */
    public <T> T run(Supplier<T> work) {
        if (slots == null) {
            return work.get();
        }
        if (!enter()) {
            log.warn("비밀번호를 확인하는 요청이 몰려 돌려보낸다 — 대기 {}건", slots.getQueueLength());
            throw new RateLimitExceededException(ErrorCode.TOO_MANY_AUTH_REQUESTS, (int) Math.max(1, waitMs / 1000));
        }
        try {
            return work.get();
        } finally {
            slots.release();
        }
    }

    private boolean enter() {
        try {
            if (slots.tryAcquire(0, TimeUnit.MILLISECONDS)) {   // 인자 없는 tryAcquire() 는 줄을 새치기한다
                return true;
            }
            if (slots.getQueueLength() >= maxWaiting) {
                return false;   // 기다려도 제시간에 차례가 안 온다. 톰캣 스레드만 붙잡는다
            }
            return slots.tryAcquire(waitMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
