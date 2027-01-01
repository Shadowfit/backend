package com.shadowfit.service.recordquestion;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;

/** 모델이 고를 수 있는 기간. 날짜는 모델이 아니라 여기서 계산한다. */
public enum QuestionPeriod {
    TODAY("오늘", "어제", true),
    YESTERDAY("어제", "그 전날", false),
    THIS_WEEK("이번 주", "지난주", true),
    LAST_WEEK("지난주", "그 전 주", false),
    THIS_MONTH("이번 달", "지난달", true),
    LAST_MONTH("지난달", "그 전 달", false),
    LAST_30_DAYS("최근 30일", "그 전 30일", false);

    final String label;
    final String previousLabel;
    /** 아직 끝나지 않은 기간 — 앞 기간과 비교하면 적게 나온다. */
    final boolean ongoing;

    QuestionPeriod(String label, String previousLabel, boolean ongoing) {
        this.label = label;
        this.previousLabel = previousLabel;
        this.ongoing = ongoing;
    }

    /** {@code from} 은 포함, {@code to} 는 미포함. */
    record Range(LocalDate from, LocalDate to) {

        /** 12월 21일~27일. 하루면 12월 21일. */
        String text() {
            LocalDate last = to.minusDays(1);
            String start = from.getMonthValue() + "월 " + from.getDayOfMonth() + "일";
            if (last.equals(from)) {
                return start;
            }
            return start + "~" + (last.getMonth() == from.getMonth() ? "" : last.getMonthValue() + "월 ") + last.getDayOfMonth() + "일";
        }
    }

    /** 끝나지 않은 기간은 오늘까지다. */
    Range range(LocalDate today) {
        LocalDate monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        LocalDate first = today.withDayOfMonth(1);
        LocalDate tomorrow = today.plusDays(1);
        return switch (this) {
            case TODAY -> new Range(today, tomorrow);
            case YESTERDAY -> new Range(today.minusDays(1), today);
            case THIS_WEEK -> new Range(monday, tomorrow);
            case LAST_WEEK -> new Range(monday.minusWeeks(1), monday);
            case THIS_MONTH -> new Range(first, tomorrow);
            case LAST_MONTH -> new Range(first.minusMonths(1), first);
            case LAST_30_DAYS -> new Range(today.minusDays(29), tomorrow);
        };
    }

    Range previous(LocalDate today) {
        LocalDate from = range(today).from();
        return switch (this) {
            case TODAY, YESTERDAY -> new Range(from.minusDays(1), from);
            case THIS_WEEK, LAST_WEEK -> new Range(from.minusWeeks(1), from);
            case THIS_MONTH, LAST_MONTH -> new Range(from.minusMonths(1), from);
            case LAST_30_DAYS -> new Range(from.minusDays(30), from);
        };
    }
}
