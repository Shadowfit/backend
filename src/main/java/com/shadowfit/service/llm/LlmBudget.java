package com.shadowfit.service.llm;

import com.shadowfit.repository.llm.LlmDailyUsageRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;

/**
 * 하루 호출 수·비용 상한 (#1680). 메모리가 아니라 DB 에 세는 이유: 재시작이나 겹쳐 뜬 두 백엔드가 상한을 두 배로 만들지 않게.
 *
 * <p>호출 수는 부르기 <b>전에</b> 하나 올린다 — 실패한 호출과 재시도도 센다. 비용은 끝난 뒤에야 알 수 있어,
 * 상한에 닿는 순간 진행 중이던 호출만큼은 넘을 수 있다.
 */
@Component
@RequiredArgsConstructor
public class LlmBudget {

    private final LlmDailyUsageRepository repository;
    private final LlmProperties properties;
    private final Clock clock;

    /** @return 오늘 몫이 남아 한 건을 잡았으면 true */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean tryReserveCall() {
        LocalDate today = LocalDate.now(clock);
        if (reserve(today)) {
            return true;
        }
        // 0행이면 상한에 닿았거나 오늘 행이 아직 없다. 행을 만들어 보고 한 번만 더 잡는다.
        repository.insertIfAbsent(today);
        return reserve(today);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void addCost(long microUsd) {
        repository.addCost(LocalDate.now(clock), microUsd);
    }

    private boolean reserve(LocalDate today) {
        LlmProperties.Budget limit = properties.getBudget();
        return repository.reserveCall(today, limit.getDailyCalls(), limit.getDailyCostMicroUsd()) > 0;
    }
}
