package com.shadowfit.repository.exercise;

import com.shadowfit.repository.exercise.SessionRepository.ScoreSample;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collection;

/**
 * 여러 세션을 합친 «평균 싱크로율» — {@link SessionRepository#AVG_SYNC_RATE_JPQL} 과 같은 식을 이미 읽어 온 세션들로 낸다.
 * 둘이 같은 값을 내는지는 {@code MetricConsistencyRaceTest} 가 본다.
 */
public final class SyncRateAverage {

    private SyncRateAverage() {
    }

    /** 동작 하나가 한 표. 점수가 있는 세션이 없으면 {@code null} — «0점» 과 «잰 적 없음» 은 다르다. */
    public static BigDecimal of(Collection<? extends ScoreSample> samples) {
        BigDecimal sum = BigDecimal.ZERO;
        long attempts = 0;
        for (ScoreSample s : samples) {
            if (s.getAvgSyncRate() != null) {
                sum = sum.add(s.getAvgSyncRate().multiply(BigDecimal.valueOf(s.getAttempts())));
                attempts += s.getAttempts();
            }
        }
        return attempts == 0 ? null : sum.divide(BigDecimal.valueOf(attempts), 2, RoundingMode.HALF_UP);
    }
}
