package com.shadowfit.service.report.llm;

import com.shadowfit.dto.report.weekly.RepCurvePointDto;
import com.shadowfit.dto.report.weekly.WeeklySummaryResponseDto;
import com.shadowfit.dto.report.weekly.WeeklyTotalsDto;
import com.shadowfit.dto.report.weekly.WorstRepFrequencyDto;
import com.shadowfit.service.llm.GeminiClient;
import com.shadowfit.service.llm.GeminiProperties;
import com.shadowfit.service.llm.LlmClient;
import com.shadowfit.service.llm.LlmResult;
import com.shadowfit.service.llm.LlmTransportException;
import com.shadowfit.service.report.WeeklySentenceRules;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.Writer;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.DoubleStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 주간 리포트 LLM 문장을 모아 두는 측정판 — 문장의 <b>뜻</b>이 맞는지는 사람이 채점한다.
 * {@link WeeklyReportOutputValidator} 는 숫자가 입력에 있던 값인지만 봐서, 방향을 뒤집어 써도 통과한다.
 *
 * <p>실제 프롬프트·템플릿 규칙·호출 코드를 그대로 쓰고 입력만 가짜다(회원 기록을 보내지 않는다). 프롬프트나 모델을 바꾸면 다시 돌린다.
 * 결과는 {@code raw-<프롬프트 버전>.jsonl} 에 남고, 이미 있으면 덮어쓰지 않고 실패한다.
 * 채점 기준과 결과: {@code loadtest/results/weekly-report-eval-2026-12-27/README.md}
 *
 * <pre>GEMINI_API_KEY=... WEEKLY_REPORT_EVAL=true ./gradlew :backend:test --rerun --tests '*WeeklyReportSentenceEvalTest'</pre>
 */
@EnabledIfEnvironmentVariable(named = "WEEKLY_REPORT_EVAL", matches = "true")
@DisplayName("주간 리포트 LLM 문장 모으기 (손으로만)")
class WeeklyReportSentenceEvalTest {

    /** 입력마다 5번 — 사용자 확정(2026-12-27). */
    private static final int ROUNDS = 5;
    // 아래 둘은 Claude 선택(사용자 미확정). 무료 티어의 분당 한도를 확인하지 않아 넉넉히 띄우고, 429·503 이면 쉬었다 다시 한다.
    private static final Duration GAP = Duration.ofSeconds(4);
    private static final Duration RETRY_WAIT = Duration.ofSeconds(30);
    private static final int MAX_ATTEMPTS = 4;

    private static final LocalDate START = LocalDate.of(2026, 12, 14);

    private final ObjectMapper mapper = JsonMapper.builder().build();

    /** 한 주 — 세션마다 회차별 싱크로율. 합계·곡선·최저 회차를 여기서 계산해 입력끼리 어긋나지 않게 한다. */
    private record Week(int activeDays, List<double[]> sessions) {
    }

    private record Scenario(String name, Week thisWeek, Week lastWeek) {
    }

    @Test
    @DisplayName("가짜 기록 12가지 × 5번을 불러 파일로 남긴다")
    void collect() throws Exception {
        GeminiProperties properties = new GeminiProperties();
        properties.setApiKey(System.getenv("GEMINI_API_KEY"));
        assertThat(properties.isEnabled()).as("GEMINI_API_KEY 가 비어 있다").isTrue();
        SimpleClientHttpRequestFactory http = new SimpleClientHttpRequestFactory();
        http.setConnectTimeout(Duration.ofSeconds(properties.getTimeoutSeconds()));
        http.setReadTimeout(Duration.ofSeconds(properties.getTimeoutSeconds()));
        LlmClient client = new GeminiClient(RestClient.builder().requestFactory(http).build(), properties,
                CircuitBreakerRegistry.ofDefaults());

        Path dir = Path.of("..", "loadtest", "results", "weekly-report-eval-" + LocalDate.now());
        Files.createDirectories(dir);
        int collected = 0;
        try (Writer out = Files.newBufferedWriter(dir.resolve("raw-" + WeeklyReportPrompt.VERSION + ".jsonl"),
                StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW)) {
            for (int round = 1; round <= ROUNDS; round++) {
                for (Scenario s : scenarios()) {
                    Map<String, Object> row = callOnce(client, s, round);
                    out.write(mapper.writeValueAsString(row) + "\n");
                    out.flush();
                    if (row.containsKey("output")) {
                        collected++;
                    }
                    Thread.sleep(GAP.toMillis());
                }
            }
        }
        assertThat(collected).as("받은 문장 수 — 모자라면 채점 결과가 60건 기준이 아니다").isEqualTo(ROUNDS * scenarios().size());
    }

    private Map<String, Object> callOnce(LlmClient client, Scenario s, int round) throws InterruptedException {
        WeeklyReportPrompt prompt = prompt(s);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("scenario", s.name());
        row.put("round", round);
        row.put("promptVersion", WeeklyReportPrompt.VERSION);
        row.put("input", mapper.readTree(prompt.userText()));
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                long start = System.nanoTime();
                LlmResult result = client.generate(prompt.toRequest());
                // 제공자끼리 비교할 때 쓴다(#1680) — 같은 입력, 같은 칸.
                row.put("provider", client.provider());
                row.put("latencyMs", Duration.ofNanos(System.nanoTime() - start).toMillis());
                row.put("costMicroUsd", client.costMicroUsd(result));
                WeeklyReportOutputValidator.Verdict verdict =
                        WeeklyReportOutputValidator.validate(result.text(), prompt.allowedNumbers());
                row.put("model", result.model());
                row.put("validator", verdict.ok() ? "ok" : verdict.reason());
                row.put("promptTokens", result.promptTokens());
                row.put("outputTokens", result.outputTokens());
                row.put("output", result.text());
                return row;
            } catch (LlmTransportException e) {
                row.put("error", e.getMessage());
                Thread.sleep(RETRY_WAIT.toMillis());
            }
        }
        return row;
    }

    private static WeeklyReportPrompt prompt(Scenario s) {
        WeeklyTotalsDto now = totals(s.thisWeek());
        WeeklyTotalsDto before = totals(s.lastWeek());
        List<RepCurvePointDto> curve = curve(s.thisWeek());
        List<WorstRepFrequencyDto> worst = worst(s.thisWeek());
        List<String> sentences = WeeklySentenceRules.build(now, before, curve, worst).sentences();
        return WeeklyReportPrompt.from(
                new WeeklySummaryResponseDto(START, START.plusDays(7), now, before, sentences), curve, worst);
    }

    private static List<Scenario> scenarios() {
        Week usual = week(3, falling(10, 78), falling(10, 76), falling(10, 77));
        return List.of(
                new Scenario("횟수↑ 싱크로율↑", week(4, falling(12, 84), falling(12, 83), falling(12, 85), falling(12, 86)), usual),
                new Scenario("횟수↓ 싱크로율↓", week(2, falling(8, 70), falling(8, 69)), usual),
                new Scenario("지난주와 같음", usual, usual),
                new Scenario("횟수↑ 싱크로율↓", week(4, falling(15, 74), falling(15, 73), falling(15, 72), falling(15, 74)), usual),
                new Scenario("횟수↓ 싱크로율↑", week(2, falling(8, 88), falling(8, 87)), usual),
                new Scenario("세션↑ 횟수↓", week(4, falling(5, 77), falling(5, 78), falling(5, 76), falling(5, 77)), usual),
                new Scenario("지난주 기록 없음", week(3, falling(10, 80), falling(10, 79), falling(9, 81)), week(0)),
                new Scenario("이번 주 1번뿐", week(1, falling(10, 75)), usual),
                new Scenario("1번뿐이고 지난주 없음", week(1, falling(8, 72)), week(0)),
                new Scenario("곡선이 평평함", week(3, shape(10, i -> 80), shape(10, i -> 80), shape(10, i -> 80)), usual),
                new Scenario("뒤로 갈수록 오름", week(3, shape(10, i -> 68 + 1.5 * i), shape(10, i -> 69 + 1.5 * i),
                        shape(10, i -> 67 + 1.5 * i)), usual),
                new Scenario("가운데만 낮음", week(3, shape(9, i -> 70 + 3 * Math.abs(i - 5)), shape(9, i -> 71 + 3 * Math.abs(i - 5)),
                        shape(9, i -> 69 + 3 * Math.abs(i - 5))), usual));
    }

    private static Week week(int activeDays, double[]... sessions) {
        return new Week(activeDays, List.of(sessions));
    }

    /** 회차마다 1.2점씩 떨어지는 세션 — 지치는 흔한 모양. */
    private static double[] falling(int reps, double first) {
        return shape(reps, i -> first - 1.2 * (i - 1));
    }

    private static double[] shape(int reps, java.util.function.IntToDoubleFunction rate) {
        return java.util.stream.IntStream.rangeClosed(1, reps).mapToDouble(rate).toArray();
    }

    private static WeeklyTotalsDto totals(Week w) {
        if (w.sessions().isEmpty()) {
            return WeeklyTotalsDto.empty();
        }
        double[] all = w.sessions().stream().flatMapToDouble(DoubleStream::of).toArray();
        double bySession = w.sessions().stream().mapToDouble(s -> DoubleStream.of(s).average().orElseThrow()).average().orElseThrow();
        return new WeeklyTotalsDto(w.sessions().size(), all.length, round(DoubleStream.of(all).average().orElseThrow()),
                round(bySession), w.activeDays());
    }

    private static List<RepCurvePointDto> curve(Week w) {
        Map<Integer, List<Double>> byRep = new TreeMap<>();
        for (double[] s : w.sessions()) {
            for (int i = 0; i < s.length; i++) {
                byRep.computeIfAbsent(i + 1, k -> new ArrayList<>()).add(s[i]);
            }
        }
        return byRep.entrySet().stream().map(e -> new RepCurvePointDto(e.getKey(),
                round(e.getValue().stream().mapToDouble(d -> d).average().orElseThrow()), e.getValue().size())).toList();
    }

    private static List<WorstRepFrequencyDto> worst(Week w) {
        Map<Integer, Long> count = new TreeMap<>();
        for (double[] s : w.sessions()) {
            int lowest = 0;
            for (int i = 1; i < s.length; i++) {
                if (s[i] < s[lowest]) {
                    lowest = i;
                }
            }
            count.merge(lowest + 1, 1L, Long::sum);
        }
        return count.entrySet().stream().map(e -> new WorstRepFrequencyDto(e.getKey(), e.getValue()))
                .sorted(Comparator.comparingLong(WorstRepFrequencyDto::count).reversed()).toList();
    }

    private static BigDecimal round(double v) {
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP);
    }
}
