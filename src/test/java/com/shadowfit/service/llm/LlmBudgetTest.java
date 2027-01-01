package com.shadowfit.service.llm;

import com.shadowfit.repository.llm.LlmDailyUsageRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.transaction.PlatformTransactionManager;

import java.sql.SQLException;
import java.time.Clock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("LLM 하루 상한 — 교착이면 다시 시도한다 (#1680)")
class LlmBudgetTest {

    private final LlmDailyUsageRepository repository = mock(LlmDailyUsageRepository.class);
    private final LlmBudget budget = new LlmBudget(
            repository, new LlmProperties(), Clock.systemUTC(), mock(PlatformTransactionManager.class));

    @Test
    @DisplayName("오늘 행을 만들다 교착이 나면 처음부터 다시 해서 잡는다")
    void retriesDeadlock() {
        when(repository.reserveCall(any(), anyInt(), anyLong())).thenReturn(0, 1);
        when(repository.insertIfAbsent(any())).thenThrow(lockFailure(1213));

        assertThat(budget.tryReserveCall()).isTrue();
    }

    @Test
    @DisplayName("교착이 이어지면 정한 횟수만 다시 하고 오류를 낸다")
    void givesUp() {
        when(repository.insertIfAbsent(any())).thenThrow(lockFailure(1213));

        assertThatThrownBy(budget::tryReserveCall).isInstanceOf(CannotAcquireLockException.class);
        verify(repository, times(LlmBudget.MAX_RETRIES + 1)).insertIfAbsent(any());
    }

    @Test
    @DisplayName("잠금 대기 시간 초과는 다시 하지 않는다")
    void doesNotRetryTimeout() {
        when(repository.insertIfAbsent(any())).thenThrow(lockFailure(1205));

        assertThatThrownBy(budget::tryReserveCall).isInstanceOf(CannotAcquireLockException.class);
        verify(repository, times(1)).insertIfAbsent(any());
    }

    private static CannotAcquireLockException lockFailure(int errorCode) {
        return new CannotAcquireLockException("lock", new SQLException("lock", "40001", errorCode));
    }
}
