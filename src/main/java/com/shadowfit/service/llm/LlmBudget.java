package com.shadowfit.service.llm;

import com.shadowfit.global.db.MySqlDeadlock;
import com.shadowfit.repository.llm.LlmDailyUsageRepository;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDate;

/**
 * 하루 호출 수·비용 상한 (#1680). 메모리가 아니라 DB 에 세는 이유: 재시작이나 겹쳐 뜬 두 백엔드가 상한을 두 배로 만들지 않게.
 *
 * <p>호출 수는 부르기 <b>전에</b> 하나 올린다 — 실패한 호출과 재시도도 센다. 비용은 끝난 뒤에야 알 수 있어,
 * 상한에 닿는 순간 진행 중이던 호출만큼은 넘을 수 있다.
 */
@Component
public class LlmBudget {

    /** Claude 선택(사용자 미확정). */
    static final int MAX_RETRIES = 5;

    private final LlmDailyUsageRepository repository;
    private final LlmProperties properties;
    private final Clock clock;
    private final TransactionTemplate tx;

    public LlmBudget(LlmDailyUsageRepository repository, LlmProperties properties, Clock clock, PlatformTransactionManager txManager) {
        this.repository = repository;
        this.properties = properties;
        this.clock = clock;
        this.tx = new TransactionTemplate(txManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * 그날 첫 호출이 동시에 오면 오늘 행을 만드는 INSERT 끼리 교착이 날 수 있다. 되돌려졌으면 처음부터 다시 한다 —
     * 교착에는 늘 이긴 쪽이 있어 다시 할 때는 대개 행이 있다. 문장마다 트랜잭션을 따로 여는 것도 교착을 줄이려는 것이다.
     *
     * @return 오늘 몫이 남아 한 건을 잡았으면 true
     */
    public boolean tryReserveCall() {
        for (int retry = 0; ; retry++) {
            try {
                return reserveOrCreate();
            } catch (PessimisticLockingFailureException e) {
                if (retry >= MAX_RETRIES || !MySqlDeadlock.isCauseOf(e)) {
                    throw e;
                }
            }
        }
    }

    private boolean reserveOrCreate() {
        LocalDate today = LocalDate.now(clock);
        if (reserve(today)) {
            return true;
        }
        // 0행이면 상한에 닿았거나 오늘 행이 아직 없다. 행을 만들어 보고 한 번만 더 잡는다.
        tx.executeWithoutResult(s -> repository.insertIfAbsent(today));
        return reserve(today);
    }

    public void addCost(long microUsd) {
        tx.executeWithoutResult(s -> repository.addCost(LocalDate.now(clock), microUsd));
    }

    private boolean reserve(LocalDate today) {
        LlmProperties.Budget limit = properties.getBudget();
        return Boolean.TRUE.equals(tx.execute(
                s -> repository.reserveCall(today, limit.getDailyCalls(), limit.getDailyCostMicroUsd()) > 0));
    }
}
