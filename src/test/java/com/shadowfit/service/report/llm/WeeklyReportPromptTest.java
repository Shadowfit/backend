package com.shadowfit.service.report.llm;

import com.shadowfit.dto.report.weekly.WeeklySummaryResponseDto;
import com.shadowfit.dto.report.weekly.WeeklyTotalsDto;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("주간 리포트 프롬프트 — 주의 모양에 맞는 지시와 입력만 준다")
class WeeklyReportPromptTest {

    private static final LocalDate MONDAY = LocalDate.of(2026, 12, 14);

    @Test
    @DisplayName("«이번 운동에서는» 지시는 1번만 운동한 주에만 들어간다")
    void singleSessionRule() {
        assertThat(prompt(totals(1), totals(3)).systemInstruction()).contains("이번 운동에서는");
        assertThat(prompt(totals(3), totals(3)).systemInstruction()).doesNotContain("이번 운동");
    }

    @Test
    @DisplayName("지난주 기록이 없으면 0 대신 «기록 없음» 을 준다")
    void noLastWeek() {
        assertThat(prompt(totals(3), WeeklyTotalsDto.empty()).userText()).contains("\"지난주\":\"기록 없음\"");
        assertThat(prompt(totals(3), totals(2)).userText()).doesNotContain("기록 없음");
    }

    @Test
    @DisplayName("두 주 중 하나라도 싱크로율이 없으면 싱크로율 비교를 시키지 않는다")
    void noSyncRate() {
        WeeklyTotalsDto noSync = new WeeklyTotalsDto(3, 30L, null, null, 3);
        String rule = WeeklyReportPrompt.NO_SYNC_COMPARISON_RULE;
        assertThat(prompt(noSync, totals(2)).systemInstruction()).contains(rule);
        assertThat(prompt(totals(3), noSync).systemInstruction()).contains(rule);
        assertThat(prompt(totals(3), totals(2)).systemInstruction()).doesNotContain(rule);
        assertThat(prompt(noSync, WeeklyTotalsDto.empty()).systemInstruction()).doesNotContain(rule);
    }

    private static WeeklyReportPrompt prompt(WeeklyTotalsDto thisWeek, WeeklyTotalsDto lastWeek) {
        return WeeklyReportPrompt.from(
                new WeeklySummaryResponseDto(MONDAY, MONDAY.plusDays(7), thisWeek, lastWeek, List.of()), List.of(), List.of());
    }

    private static WeeklyTotalsDto totals(int sessions) {
        return new WeeklyTotalsDto(sessions, sessions * 10L, new BigDecimal("71.60"), new BigDecimal("71.60"), sessions);
    }
}
