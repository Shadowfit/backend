package com.shadowfit.model.llm;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDate;

/** 하루치 LLM 호출 수와 비용(V67, #1680). 회원별이 아니라 서비스 전체 합이다. */
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "llm_daily_usage")
public class LlmDailyUsage {

    @Id
    @Column(name = "usage_date")
    private LocalDate usageDate;

    @Column(nullable = false)
    private int calls;

    @Column(name = "cost_micro_usd", nullable = false)
    private long costMicroUsd;
}
