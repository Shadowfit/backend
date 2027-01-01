package com.shadowfit.service.recordquestion;

import com.shadowfit.dto.report.weekly.WeeklyTotalsDto;
import com.shadowfit.dto.report.weekly.WorstRepFrequencyDto;
import com.shadowfit.repository.report.WeeklySummaryQueryRepository;
import com.shadowfit.service.recordquestion.QuestionPeriod.Range;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 고른 조회를 돌려 답 문장을 만든다. 답 속 숫자는 모두 여기서 읽은 값이다. 날짜를 같이 적어 기간을 잘못 고르면 회원이 알아볼 수 있다. */
@Component
@RequiredArgsConstructor
class RecordAnswers {

    private final WeeklySummaryQueryRepository records;

    @Transactional(readOnly = true)
    public String answer(Long memberId, QuestionTool tool, QuestionPeriod period, LocalDate today) {
        Range range = period.range(today);
        WeeklyTotalsDto now = totals(memberId, range);
        String when = period.label + "(" + range.text() + ")";
        return switch (tool) {
            case TOTALS -> now.isEmpty() ? when + "에는 완료한 운동이 없어요." : when + "에는 " + describe(now);
            case COMPARE -> compare(when, now, period, period.previous(today), memberId);
            case WEAK_REP -> now.isEmpty() ? when + "에는 완료한 운동이 없어요." : when + weakRep(
                    records.worstRepDistributionBetween(memberId, range.from().atStartOfDay(), range.to().atStartOfDay()));
            default -> throw new IllegalArgumentException("조회가 아니다: " + tool);
        };
    }

    private WeeklyTotalsDto totals(Long memberId, Range range) {
        return records.totalsBetween(memberId, range.from().atStartOfDay(), range.to().atStartOfDay());
    }

    private static String describe(WeeklyTotalsDto t) {
        String text = t.activeDays() + "일 동안 " + t.sessions() + "번 운동했고, 모두 " + t.totalReps() + "회 했어요.";
        return t.repWeightedSyncRate() == null ? text : text + " 평균 싱크로율은 " + plain(t.repWeightedSyncRate()) + "점이에요.";
    }

    private String compare(String when, WeeklyTotalsDto now, QuestionPeriod period, Range previousRange, Long memberId) {
        WeeklyTotalsDto before = totals(memberId, previousRange);
        String beforeWhen = period.previousLabel + "(" + previousRange.text() + ")";
        if (now.isEmpty() && before.isEmpty()) {
            return beforeWhen + "에도 " + when + "에도 완료한 운동이 없어요.";
        }
        if (before.isEmpty()) {
            return beforeWhen + "에는 완료한 운동이 없어 비교할 수 없어요. " + when + "에는 " + describe(now);
        }
        StringBuilder text = new StringBuilder(beforeWhen).append("에 비해 ").append(when).append("에는 총 횟수가 ")
                .append(change(BigDecimal.valueOf(before.totalReps()), BigDecimal.valueOf(now.totalReps()), "회", "회로 ", "늘었어요", "줄었어요"));
        if (now.repWeightedSyncRate() != null && before.repWeightedSyncRate() != null) {
            text.append(" 평균 싱크로율은 ")
                    .append(change(before.repWeightedSyncRate(), now.repWeightedSyncRate(), "점", "점으로 ", "올랐어요", "내려갔어요"));
        }
        return period.ongoing ? text.append(" 아직 끝나지 않은 기간이라 적게 나올 수 있어요.").toString() : text.toString();
    }

    private static String change(BigDecimal from, BigDecimal to, String unit, String unitTo, String up, String down) {
        int direction = to.compareTo(from);
        return direction == 0 ? plain(to) + unitTo + "같아요."
                : plain(from) + unit + "에서 " + plain(to) + unitTo + (direction > 0 ? up : down) + ".";
    }

    /** 한 번뿐이거나 동률이면 «자주» 라고 하지 않는다. */
    private static String weakRep(List<WorstRepFrequencyDto> distribution) {
        if (distribution.isEmpty() || distribution.get(0).count() < 2
                || distribution.size() > 1 && distribution.get(1).count() == distribution.get(0).count()) {
            return "에는 유난히 자주 흔들린 회차가 없어요.";
        }
        WorstRepFrequencyDto top = distribution.get(0);
        return "에는 " + top.repNumber() + "회차에서 가장 자주 흔들렸어요. 싱크로율이 그 회차에서 가장 낮았던 운동이 " + top.count() + "번이에요.";
    }

    private static String plain(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }
}
