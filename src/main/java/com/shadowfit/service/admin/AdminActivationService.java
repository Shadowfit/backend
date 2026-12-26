package com.shadowfit.service.admin;

import com.shadowfit.dto.admin.AdminActivationWeekDto;
import com.shadowfit.model.exercise.Status;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.repository.exercise.SessionRepository;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 가입 → 첫 운동 시작 → 첫 운동 완료 → 7일 안 재방문을 가입한 주별로 센다(이슈 #1310). 이미 있는 가입·세션 기록만 읽는다.
 *
 * <p>아래 기준은 모두 Claude 선택(사용자 미확정)이다.
 * <ul>
 *   <li><b>완료</b> — 출석과 같은 규칙({@link SessionRepository#MEASURED_JPQL}). 아무것도 측정하지 못한 완료는 «해 봤다» 고 보기 어렵다.</li>
 *   <li><b>재방문</b> — 첫 완료 «다음 날부터» 7일 안에 운동을 다시 시작. 같은 날 한 번 더 한 것은 돌아온 것이 아니다. 앱을 열기만 한
 *       것은 기록이 없어 셀 수 없다.</li>
 *   <li><b>7일이 안 지난 회원은 재방문 계산에서 뺀다</b>(이미 돌아왔어도). 넣으면 최근 주의 비율이 늘 낮거나, 돌아온 사람만 세어 높게 나온다.</li>
 *   <li><b>탈퇴한 회원</b>은 기록이 지워져 셀 수 없다. 탈퇴가 많으면 비율이 실제보다 좋게 나온다. 세려면 탈퇴 때 따로 남겨야 한다.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class AdminActivationService {

    static final int RETURN_DAYS = 7;
    private static final int MAX_WEEKS = 26;

    private final EntityManager em;
    private final Clock clock; // «지금» 의 기준 — ClockConfig 빈(#640)

    /** 최근 {@code weeks} 주(이번 주 포함). 최근 주부터. 가입이 없는 주도 0 으로 채운다. */
    @Transactional(readOnly = true)
    public List<AdminActivationWeekDto> weekly(int weeks) {
        LocalDate today = LocalDate.now(clock);
        LocalDate thisWeek = mondayOf(today);
        int safeWeeks = Math.clamp(weeks, 1, MAX_WEEKS);
        LocalDateTime from = thisWeek.minusWeeks(safeWeeks - 1L).atStartOfDay();

        Map<LocalDate, long[]> counts = new HashMap<>();
        Map<Long, TreeMap<LocalDate, Boolean>> days = workoutDays(from);
        for (Object[] m : em.createQuery(
                        "select m.id, m.createdAt from Member m where m.createdAt >= :from and m.role = :role", Object[].class)
                .setParameter("from", from).setParameter("role", UserRole.USER).getResultList()) {
            long[] c = counts.computeIfAbsent(mondayOf(((LocalDateTime) m[1]).toLocalDate()), k -> new long[5]);
            count(c, days.get((Long) m[0]), today);
        }

        List<AdminActivationWeekDto> out = new ArrayList<>(safeWeeks);
        for (int i = 0; i < safeWeeks; i++) {
            LocalDate week = thisWeek.minusWeeks(i);
            long[] c = counts.getOrDefault(week, new long[5]);
            out.add(new AdminActivationWeekDto(week, c[0], c[1], c[2], c[3], c[4]));
        }
        return out;
    }

    /** 회원 한 명을 단계마다 더한다. {@code days} 는 운동한 날 → 그날 마친 운동이 있나. 운동한 적이 없으면 null. */
    private static void count(long[] c, TreeMap<LocalDate, Boolean> days, LocalDate today) {
        c[0]++;
        if (days == null) return;
        c[1]++;
        LocalDate first = days.entrySet().stream().filter(Map.Entry::getValue).map(Map.Entry::getKey).findFirst().orElse(null);
        if (first == null) return;
        c[2]++;
        LocalDate last = first.plusDays(RETURN_DAYS);
        if (!last.isBefore(today)) return;
        c[3]++;
        if (!days.subMap(first, false, last, true).isEmpty()) c[4]++;
    }

    /** 그 기간에 가입한 회원의 운동한 날. 회원마다 하루 한 줄이라 세션이 많아도 줄 수는 «회원 × 운동한 날» 이다. */
    private Map<Long, TreeMap<LocalDate, Boolean>> workoutDays(LocalDateTime joinedFrom) {
        Map<Long, TreeMap<LocalDate, Boolean>> days = new HashMap<>();
        for (Object[] r : em.createQuery(
                        "select s.member.id, cast(s.startTime as date), "
                                + "max(case when s.status = :done and " + SessionRepository.MEASURED_JPQL + " then 1 else 0 end) "
                                + "from Session s where s.member.createdAt >= :from and s.member.role = :role "
                                + "group by s.member.id, cast(s.startTime as date)", Object[].class)
                .setParameter("done", Status.COMPLETED).setParameter("from", joinedFrom).setParameter("role", UserRole.USER)
                .getResultList()) {
            days.computeIfAbsent((Long) r[0], k -> new TreeMap<>())
                    .put(((java.sql.Date) r[1]).toLocalDate(), ((Number) r[2]).intValue() == 1);
        }
        return days;
    }

    private static LocalDate mondayOf(LocalDate day) {
        return day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }
}
