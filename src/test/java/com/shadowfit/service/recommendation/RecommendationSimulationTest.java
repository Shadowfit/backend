package com.shadowfit.service.recommendation;

import com.shadowfit.model.exercise.Session;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.SelectedPersona;
import com.shadowfit.model.member.WorkoutLevel;
import com.shadowfit.repository.exercise.SessionRepository;
import com.shadowfit.repository.member.MemberRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.function.IntUnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 가상 회원으로 24주를 돌려 추천이 이상해지는 경우를 찾는다 (#1545, recommendation-algorithm.md §12).
 *
 * <p>가정과 기준은 §12-1 에 결과를 보기 전에 적었다. 점수를 내는 방법이 지어낸 가정이라 <b>운동 효과나 안전의 근거로 쓰지 않는다</b>.
 * 난수 씨앗이 고정이라 돌릴 때마다 같은 표가 나온다: {@code build/reports/recommendation-simulation.txt}.
 */
@DisplayName("가상 회원으로 본 추천")
class RecommendationSimulationTest {

    private static final int WEEKS = 24;
    private static final int MEMBERS = 200;
    private static final LocalDateTime START = LocalDateTime.of(2027, 1, 4, 19, 0);

    /** 끝낸 운동 하나. {@code cap} 은 그때 감당하던 난이도. */
    record Done(LocalDateTime at, int day, int level, double score, int reps, int cap) {}

    enum Odd { 출렁임, 지나침, 멈춤, 못_채웠는데_올림, 쉬고_와서_그대로, 하루_때문에_내림, 급하게_늘림 }

    /** 바꿔 볼 규칙. window = 최근 몇 번, needReps = 횟수를 보나, restDrop = 4주 넘게 쉬면 몇 단계, lowTwice = 두 번 이어 낮아야 내리나,
     * extra = 처음 실험의 결과를 본 뒤 더한 둘: 세 번 모두 목표의 80%를 못 채우면 내리고, 올린 지 7일 안에는 또 올리지 않는다. */
    record Rule(String name, int window, boolean needReps, int restDrop, boolean lowTwice, boolean extra) {}

    private static final Rule OLD = new Rule("2026-12-30 규칙", 3, true, 0, false, false);
    private static final Rule NOW = new Rule("지금 규칙", 3, true, 2, true, true);
    private static final List<Rule> RULES = List.of(OLD, new Rule("최근 5번", 5, true, 0, false, false),
            new Rule("횟수 안 봄", 3, false, 0, false, false), new Rule("쉬면 -2", 3, true, 2, false, false),
            new Rule("두 번 낮으면", 3, true, 0, true, false), NOW);

    enum Persona {
        꾸준함(WorkoutLevel.BEGINNER, d -> 5 + d / 42, 90, 3),
        매일_함(WorkoutLevel.STARTER, d -> 4 + d / 42, 92, 2),
        초보(WorkoutLevel.STARTER, d -> 1 + d / 42, 70, 5),
        자주_쉼(WorkoutLevel.BEGINNER, d -> 5, 88, 4),
        들쭉날쭉(WorkoutLevel.INTERMEDIATE, d -> 6, 75, 15),
        다쳤다_돌아옴(WorkoutLevel.ADVANCED, d -> d < 56 ? 8 : Math.min(8, 3 + Math.max(0, d - 112) / 14), 90, 3),
        피곤한_날(WorkoutLevel.INTERMEDIATE, d -> 6, 88, 3),
        점수_오류(WorkoutLevel.INTERMEDIATE, d -> 6, 88, 3),
        하다_맒(WorkoutLevel.STARTER, d -> 3, 93, 2),
        너무_높게_고름(WorkoutLevel.EXPERT, d -> 2, 90, 3);

        final WorkoutLevel chosen;
        final IntUnaryOperator cap;
        final double mean;
        final double sd;

        Persona(WorkoutLevel chosen, IntUnaryOperator cap, double mean, double sd) {
            this.chosen = chosen;
            this.cap = cap;
            this.mean = mean;
            this.sd = sd;
        }

        List<Integer> days(Random r) {
            List<Integer> days = new ArrayList<>();
            for (int d = 0; d < WEEKS * 7; d++) {
                boolean train = switch (this) {
                    case 매일_함 -> true;
                    case 자주_쉼 -> days.isEmpty() || d - days.getLast() >= 10 + r.nextInt(12);
                    case 다쳤다_돌아옴 -> (d < 56 || d >= 112) && (d % 7 == 0 || d % 7 == 2 || d % 7 == 4);
                    default -> d % 7 == 0 || d % 7 == 2 || d % 7 == 4;
                };
                if (train) days.add(d);
            }
            return days;
        }

        Done train(int day, int level, Random r) {
            int capNow = Math.min(10, cap.applyAsInt(day));
            int over = Math.max(0, level - capNow);
            double usual = this == 초보 ? Math.min(90, mean + day / 7) : mean;
            double score = usual - 5 * over + r.nextGaussian() * sd;
            int chance = r.nextInt(60); // 12번에 한 번, 20번에 한 번
            if (this == 피곤한_날 && chance < 5) score -= 35;
            if (this == 점수_오류 && chance < 3) score = 5 + r.nextInt(16);
            double part = (this == 하다_맒 ? 0.6 : 1) * Math.max(0.2, 1 - 0.08 * over);
            double shown = BigDecimal.valueOf(Math.clamp(score, 0, 100)).setScale(2, RoundingMode.HALF_UP).doubleValue();
            return new Done(START.plusDays(day), day, level, shown, (int) Math.floor(goal(level) * part + 1e-9), capNow);
        }
    }

    interface Recommender { int next(Persona p, List<Done> history, int day); }

    static int goal(int level) { return 10 + (level - 1) * 2; }

    static int startLevel(WorkoutLevel w) { return 1 + 2 * w.ordinal(); }

    /** RecommendationService 의 복제. 조건만 바꿔 볼 수 있다. 지금 규칙에서 서비스와 같은지는 아래 시험이 본다. */
    static int copy(Rule rule, Persona p, List<Done> h, int day) {
        if (h.isEmpty()) return startLevel(p.chosen);
        Done last = h.getLast();
        if (rule.restDrop > 0 && day - last.day > 28) return Math.max(1, last.level - rule.restDrop);
        List<Done> same = new ArrayList<>();
        for (int i = h.size() - 1; i >= 0 && same.size() < rule.window && h.get(i).level == last.level
                && (rule.restDrop == 0 || same.isEmpty() || same.getLast().day - h.get(i).day <= 28); i--) same.add(h.get(i));
        double avg = BigDecimal.valueOf(same.stream().mapToDouble(Done::score).sum() / same.size()).setScale(2, RoundingMode.HALF_UP).doubleValue();
        if (rule.lowTwice ? same.size() >= 2 && same.get(0).score < 60 && same.get(1).score < 60 : avg < 60) return Math.max(1, last.level - 1);
        if (rule.extra) {
            if (same.size() == rule.window && same.stream().allMatch(d -> d.reps < goal(d.level) * 0.8)) return Math.max(1, last.level - 1);
            int first = h.size() - 1;
            while (first > 0 && h.get(first - 1).level == last.level && h.get(first).day - h.get(first - 1).day <= 28) first--;
            if (first > 0 && h.get(first - 1).level < last.level && day - h.get(first).day < 7) return last.level;
        }
        boolean full = !rule.needReps || same.stream().allMatch(d -> d.reps >= goal(d.level));
        return avg >= 85 && same.size() == rule.window && full ? Math.min(10, last.level + 1) : last.level;
    }

    /** 실제 서비스를 그대로 부른다. 저장소만 메모리로 바꾼다. */
    static int service(Persona p, List<Done> h, int day) {
        Member member = Member.builder().id(1L).workoutLevel(p.chosen).selectedPersona(SelectedPersona.BEGINNER).build();
        List<Session> newest = new ArrayList<>(h.subList(Math.max(0, h.size() - 30), h.size()).stream()
                .map(d -> Session.builder().startTime(d.at).difficultyLevel(d.level).targetRepsPerSet(goal(d.level)).totalReps(d.reps)
                        .avgSyncRate(BigDecimal.valueOf(d.score).setScale(2, RoundingMode.HALF_UP)).build()).toList());
        Collections.reverse(newest);
        return new RecommendationService(fake(SessionRepository.class, newest), fake(MemberRepository.class, Optional.of(member)),
                Clock.fixed(START.plusDays(day).atZone(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault()))
                .getNextSessionRecommendation(1L, 1L).difficultyLevel();
    }

    private static <T> T fake(Class<T> type, Object answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> answer));
    }

    static List<Done> run(Persona p, long seed, Recommender rec) {
        Random days = new Random(seed);
        Random scores = new Random(seed * 31 + 7);
        List<Done> h = new ArrayList<>();
        for (int day : p.days(days)) h.add(p.train(day, rec.next(p, h, day), scores));
        return h;
    }

    static Map<Odd, Integer> odd(List<Done> h) {
        Map<Odd, Integer> found = new EnumMap<>(Odd.class);
        int turns = 0;
        int direction = 0;
        int highSince = -1;
        int lowSince = -1;
        for (int i = 0; i < h.size(); i++) {
            Done d = h.get(i);
            highSince = d.level - d.cap >= 3 ? (highSince < 0 ? d.day : highSince) : -1;
            lowSince = d.cap - d.level >= 3 ? (lowSince < 0 ? d.day : lowSince) : -1;
            if (highSince >= 0 && d.day - highSince > 28) found.merge(Odd.지나침, 1, Integer::sum);
            if (lowSince >= 0 && d.day - lowSince > 56) found.merge(Odd.멈춤, 1, Integer::sum);
            for (int j = i - 1; j >= 0 && d.day - h.get(j).day <= 7; j--) {
                if (goal(d.level) > goal(h.get(j).level) * 1.3) { found.merge(Odd.급하게_늘림, 1, Integer::sum); break; }
            }
            if (i == 0) continue;
            Done prev = h.get(i - 1);
            int step = Integer.compare(d.level, prev.level);
            if (step != 0) {
                if (direction != 0 && step != direction) turns++;
                direction = step;
            }
            if (step > 0 && h.subList(Math.max(0, i - 3), i).stream().anyMatch(x -> x.reps < goal(x.level))) found.merge(Odd.못_채웠는데_올림, 1, Integer::sum);
            if (d.day - prev.day > 28 && step >= 0) found.merge(Odd.쉬고_와서_그대로, 1, Integer::sum);
            if (step < 0 && prev.score < 60 && i >= 4 && i + 3 <= h.size()
                    && h.subList(i - 4, i - 1).stream().allMatch(x -> x.score >= 60)
                    && h.subList(i, i + 3).stream().allMatch(x -> x.score >= 60)) found.merge(Odd.하루_때문에_내림, 1, Integer::sum);
        }
        if (turns > 6) found.put(Odd.출렁임, turns);
        return found;
    }

    @Test
    @DisplayName("복제 규칙은 실제 서비스와 매번 같은 난이도를 낸다")
    void copyMatchesService() {
        for (Persona p : Persona.values()) {
            for (int seed = 0; seed < 20; seed++) {
                run(p, seed, (who, h, day) -> {
                    int real = service(who, h, day);
                    assertThat(copy(NOW, who, h, day)).as("%s %d일째", who, day).isEqualTo(real);
                    return real;
                });
            }
        }
    }

    @Test
    @DisplayName("규칙 6개로 회원 10종류를 200명씩 24주 돌려 표를 남긴다")
    void table() throws Exception {
        StringBuilder out = new StringBuilder();
        for (Rule rule : RULES) {
            out.append("\n[").append(rule.name).append("] 걸린 회원 % (24주 뒤 난이도 중앙값, 가장 낮은~높은)\n");
            for (Persona p : Persona.values()) {
                Map<Odd, Integer> members = new EnumMap<>(Odd.class);
                List<Integer> last = new ArrayList<>();
                double turns = 0;
                for (int seed = 0; seed < MEMBERS; seed++) {
                    List<Done> h = run(p, seed, rule == NOW ? RecommendationSimulationTest::service : (who, x, day) -> copy(rule, who, x, day));
                    odd(h).keySet().forEach(o -> members.merge(o, 1, Integer::sum));
                    last.add(h.getLast().level);
                    for (int i = 1; i < h.size(); i++) if (h.get(i).level != h.get(i - 1).level) turns++;
                }
                Collections.sort(last);
                out.append(String.format("%-10s 끝 %d (%d~%d) 바뀜 %.1f번 |", p, last.get(MEMBERS / 2), last.getFirst(), last.getLast(), turns / MEMBERS));
                members.forEach((o, n) -> out.append(' ').append(o).append(' ').append(Math.round(100.0 * n / MEMBERS)).append('%'));
                out.append('\n');
            }
        }
        Path report = Path.of("build", "reports", "recommendation-simulation.txt");
        Files.createDirectories(report.getParent());
        Files.writeString(report, out);
        assertThat(out.toString().lines().filter(l -> l.contains(" 끝 "))).hasSize(RULES.size() * Persona.values().length);
    }

    // 아래 넷은 처음 실험에서 이상했던 경우다. 2026-12-31 에 규칙을 고쳐 막았다(§12-4).

    @Test
    @DisplayName("목표의 절반만 채우면 점수가 60점 이상이어도 난이도가 내려간다")
    void doesNotStayTooHigh() {
        assertThat(service(Persona.너무_높게_고름, List.of(done(0, 7, 65, 11), done(2, 7, 65, 11), done(4, 7, 65, 11)), 7)).isEqualTo(6);
    }

    @Test
    @DisplayName("여덟 주를 쉬면 쉬기 전보다 두 단계 낮게 시작한다")
    void dropsAfterLongRest() {
        assertThat(service(Persona.다쳤다_돌아옴, List.of(done(0, 7, 90, 22), done(2, 7, 90, 22), done(4, 7, 90, 22)), 60)).isEqualTo(5);
    }

    @Test
    @DisplayName("난이도가 바뀐 직후에도 낮은 점수 하루로는 내려가지 않는다")
    void oneBadDayRightAfterChange() {
        assertThat(service(Persona.점수_오류, List.of(done(0, 5, 88, 18), done(2, 5, 88, 18), done(4, 5, 88, 18), done(7, 6, 15, 20)), 9)).isEqualTo(6);
    }

    @Test
    @DisplayName("매일 해도 7일 안에는 한 단계만 오른다")
    void risesOneLevelAWeek() {
        List<Done> h = new ArrayList<>();
        for (int day = 0; day < 11; day++) {
            int level = service(Persona.매일_함, h, day);
            h.add(done(day, level, 92, goal(level)));
        }
        assertThat(h.stream().map(Done::level)).containsExactly(1, 1, 1, 2, 2, 2, 2, 2, 2, 2, 3);
    }

    private static Done done(int day, int level, double score, int reps) {
        return new Done(START.plusDays(day), day, level, score, reps, 0);
    }
}
