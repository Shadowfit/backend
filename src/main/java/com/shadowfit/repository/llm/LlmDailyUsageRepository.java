package com.shadowfit.repository.llm;

import com.shadowfit.model.llm.LlmDailyUsage;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;

public interface LlmDailyUsageRepository extends JpaRepository<LlmDailyUsage, LocalDate> {

    /** 상한 확인과 증가를 한 문장으로 — 읽고 나서 올리면 동시에 부른 둘이 같은 마지막 한 건을 잡는다. */
    @Modifying(clearAutomatically = true)
    @Query("""
            update LlmDailyUsage u set u.calls = u.calls + 1
             where u.usageDate = :day and u.calls < :maxCalls and u.costMicroUsd < :maxCost""")
    int reserveCall(@Param("day") LocalDate day, @Param("maxCalls") int maxCalls, @Param("maxCost") long maxCost);

    /** INSERT IGNORE 가 아닌 이유는 #219 — 중복 말고 다른 오류까지 삼킨다. */
    @Modifying(clearAutomatically = true)
    @Query(value = """
            INSERT INTO llm_daily_usage (usage_date, calls, cost_micro_usd) VALUES (:day, 0, 0)
            ON DUPLICATE KEY UPDATE calls = calls""", nativeQuery = true)
    int insertIfAbsent(@Param("day") LocalDate day);

    @Modifying(clearAutomatically = true)
    @Query("update LlmDailyUsage u set u.costMicroUsd = u.costMicroUsd + :cost where u.usageDate = :day")
    int addCost(@Param("day") LocalDate day, @Param("cost") long cost);
}
