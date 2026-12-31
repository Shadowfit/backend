package com.shadowfit.service.recordquestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.shadowfit.dto.report.weekly.WeeklyTotalsDto;
import com.shadowfit.dto.report.weekly.WorstRepFrequencyDto;
import com.shadowfit.repository.report.WeeklySummaryQueryRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@DisplayName("내 기록에 묻기 — 답 문장과 기간")
class RecordAnswersTest {

    private static final long ME = 7L;
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 31); // 목요일

    private final WeeklySummaryQueryRepository records = mock(WeeklySummaryQueryRepository.class);
    private final RecordAnswers answers = new RecordAnswers(records);

    @Test
    @DisplayName("횟수·날·싱크로율을 기간과 함께 말한다")
    void totals() {
        given(LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, 28), 2, 58, "73.70", 2);
        assertThat(ask(QuestionTool.TOTALS, QuestionPeriod.LAST_WEEK))
                .isEqualTo("지난주(12월 21일~27일)에는 2일 동안 2번 운동했고, 모두 58회 했어요. 평균 싱크로율은 73.7점이에요.");
    }

    @Test
    @DisplayName("기록이 없으면 0 이라고 하지 않고 없다고 한다. 싱크로율이 없으면 말하지 않는다")
    void missing() {
        when(records.totalsBetween(eq(ME), any(), any())).thenReturn(WeeklyTotalsDto.empty());
        for (QuestionTool tool : List.of(QuestionTool.TOTALS, QuestionTool.WEAK_REP)) {
            assertThat(ask(tool, QuestionPeriod.TODAY)).isEqualTo("오늘(12월 31일)에는 완료한 운동이 없어요.");
        }
        assertThat(ask(QuestionTool.COMPARE, QuestionPeriod.YESTERDAY))
                .isEqualTo("그 전날(12월 29일)에도 어제(12월 30일)에도 완료한 운동이 없어요.");

        given(LocalDate.of(2026, 12, 30), TODAY, 1, 20, null, 1);
        assertThat(ask(QuestionTool.TOTALS, QuestionPeriod.YESTERDAY)).endsWith("모두 20회 했어요.");
        assertThat(ask(QuestionTool.COMPARE, QuestionPeriod.YESTERDAY)).contains("비교할 수 없어요").doesNotContain("늘었어요");
    }

    @Test
    @DisplayName("비교는 방향을 값에서 정하고, 끝나지 않은 기간이면 그렇다고 말한다")
    void compare() {
        given(LocalDate.of(2026, 12, 28), LocalDate.of(2027, 1, 1), 1, 30, "80", 1);
        given(LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, 28), 2, 58, "73.71", 2);
        given(LocalDate.of(2026, 12, 14), LocalDate.of(2026, 12, 21), 2, 58, "75", 2);
        assertThat(ask(QuestionTool.COMPARE, QuestionPeriod.THIS_WEEK)).isEqualTo(
                "지난주(12월 21일~27일)에 비해 이번 주(12월 28일~31일)에는 총 횟수가 58회에서 30회로 줄었어요."
                        + " 평균 싱크로율은 73.71점에서 80점으로 올랐어요. 아직 끝나지 않은 기간이라 적게 나올 수 있어요.");
        assertThat(ask(QuestionTool.COMPARE, QuestionPeriod.LAST_WEEK)).isEqualTo(
                "그 전 주(12월 14일~20일)에 비해 지난주(12월 21일~27일)에는 총 횟수가 58회로 같아요."
                        + " 평균 싱크로율은 75점에서 73.71점으로 내려갔어요.");
    }

    @Test
    @DisplayName("한 번뿐이거나 동률이면 «자주 흔들렸다» 고 하지 않는다")
    void weakRep() {
        given(LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, 28), 3, 58, "73", 2);
        worst(new WorstRepFrequencyDto(4, 2), new WorstRepFrequencyDto(1, 1));
        assertThat(ask(QuestionTool.WEAK_REP, QuestionPeriod.LAST_WEEK)).isEqualTo(
                "지난주(12월 21일~27일)에는 4회차에서 가장 자주 흔들렸어요. 싱크로율이 그 회차에서 가장 낮았던 운동이 2번이에요.");
        worst(new WorstRepFrequencyDto(4, 1));
        assertThat(ask(QuestionTool.WEAK_REP, QuestionPeriod.LAST_WEEK)).contains("없어요");
        worst(new WorstRepFrequencyDto(1, 2), new WorstRepFrequencyDto(4, 2));
        assertThat(ask(QuestionTool.WEAK_REP, QuestionPeriod.LAST_WEEK)).contains("없어요");
    }

    @ParameterizedTest(name = "{0} {1} → {2}~{3}, 앞은 {4}부터")
    @CsvSource({
            "2026-12-31, THIS_WEEK,    2026-12-28, 2027-01-01, 2026-12-21",
            "2026-12-28, THIS_WEEK,    2026-12-28, 2026-12-29, 2026-12-21",
            "2027-01-03, LAST_WEEK,    2026-12-21, 2026-12-28, 2026-12-14",
            "2027-01-01, THIS_MONTH,   2027-01-01, 2027-01-02, 2026-12-01",
            "2027-03-31, LAST_MONTH,   2027-02-01, 2027-03-01, 2027-01-01",
            "2027-01-01, YESTERDAY,    2026-12-31, 2027-01-01, 2026-12-30",
            "2026-12-31, LAST_30_DAYS, 2026-12-02, 2027-01-01, 2026-11-02"})
    void ranges(LocalDate today, QuestionPeriod period, LocalDate from, LocalDate to, LocalDate previousFrom) {
        assertThat(period.range(today)).isEqualTo(new QuestionPeriod.Range(from, to));
        assertThat(period.previous(today)).isEqualTo(new QuestionPeriod.Range(previousFrom, from));
    }

    @Test
    void rangeText() {
        assertThat(new QuestionPeriod.Range(LocalDate.of(2026, 12, 28), LocalDate.of(2027, 1, 4)).text()).isEqualTo("12월 28일~1월 3일");
    }

    private String ask(QuestionTool tool, QuestionPeriod period) {
        return answers.answer(ME, tool, period, TODAY);
    }

    private void given(LocalDate from, LocalDate to, long sessions, long reps, String sync, long days) {
        BigDecimal rate = sync == null ? null : new BigDecimal(sync);
        when(records.totalsBetween(ME, from.atStartOfDay(), to.atStartOfDay()))
                .thenReturn(new WeeklyTotalsDto(sessions, reps, rate, rate, days));
    }

    private void worst(WorstRepFrequencyDto... rows) {
        when(records.worstRepDistributionBetween(eq(ME), any(), any())).thenReturn(List.of(rows));
    }
}
