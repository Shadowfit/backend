package com.shadowfit.integration;

import com.shadowfit.repository.llm.LlmDailyUsageRepository;
import com.shadowfit.service.llm.LlmBudget;
import com.shadowfit.service.llm.LlmProperties;
import com.shadowfit.support.MySqlContainerSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("race")
@DisplayName("LLM 하루 상한 (실 MySQL, #1680)")
class LlmBudgetMySqlTest extends MySqlContainerSupport {

    @Autowired private LlmBudget budget;
    @Autowired private LlmProperties properties;
    @Autowired private LlmDailyUsageRepository repository;

    // 설정 빈은 다른 시험과 나눠 쓰는 컨텍스트에 있다 — 끝나면 되돌린다.
    private LlmProperties.Budget original;

    @BeforeEach
    void setUp() {
        original = properties.getBudget();
        repository.deleteAll();
    }

    @AfterEach
    void tearDown() {
        properties.setBudget(original);
        repository.deleteAll();
    }

    @RepeatedTest(20) // 한 번만 돌리면 교착이 있어도 대개 통과한다
    @DisplayName("오늘 행이 없는 상태에서 동시에 20번 불러도 상한 5번만 통과한다")
    void concurrentCallsStopAtTheLimit() throws Exception {
        limit(5, 1_000_000);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return budget.tryReserveCall();
                }));
            }
            start.countDown();
            int passed = 0;
            for (Future<Boolean> result : results) {
                passed += result.get() ? 1 : 0;
            }
            assertThat(passed).isEqualTo(5);
            assertThat(repository.findAll()).singleElement().satisfies(u -> assertThat(u.getCalls()).isEqualTo(5));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("비용이 상한에 닿으면 호출 수가 남아도 막는다")
    void costLimit() {
        limit(100, 1_000);
        assertThat(budget.tryReserveCall()).isTrue();
        budget.addCost(999);
        assertThat(budget.tryReserveCall()).isTrue();
        budget.addCost(1);
        assertThat(budget.tryReserveCall()).isFalse();
    }

    private void limit(int calls, long costMicroUsd) {
        LlmProperties.Budget limit = new LlmProperties.Budget();
        limit.setDailyCalls(calls);
        limit.setDailyCostMicroUsd(costMicroUsd);
        properties.setBudget(limit);
    }
}
