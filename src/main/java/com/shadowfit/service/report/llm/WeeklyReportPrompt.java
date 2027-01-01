package com.shadowfit.service.report.llm;

import com.shadowfit.global.security.config.JacksonConfig;
import com.shadowfit.service.llm.LlmRequest;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import com.shadowfit.dto.report.weekly.RepCurvePointDto;
import com.shadowfit.dto.report.weekly.WeeklySummaryResponseDto;
import com.shadowfit.dto.report.weekly.WeeklyTotalsDto;
import com.shadowfit.dto.report.weekly.WorstRepFrequencyDto;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 주간 리포트 프롬프트 v5 (report-generation-llm.md §3 «LLM 이 하는 것 딱 셋» 중 ㄱ·ㄴ — §14-3 C-a).
 *
 * <p><b>입력은 집계 숫자만</b>이다 — 원본 pose·이름·이메일·세션 id 없음. 무료 티어 «입력이 학습에 쓰일 수 있음»(§7 ③)
 * 리스크의 면적이 이만큼이다. 키는 <b>한국어 라벨</b>로 준다 — 2026-09-14 실측에서 영문 필드명({@code totalReps})을
 * 그대로 문장에 쓰는 출력이 나왔다. 템플릿 문장도 같이 준다 — 규칙이 이미 «사실» 로 판정한 것을 LLM 이 다시
 * 계산하지 않게 하려는 것이다.
 *
 * <p>v2(2026-12-27): v1 문장 60개를 채점하니 틀린 문장은 없었지만, 기록이 없던 지난주와 비교해 «늘었다» 고 하거나 1번뿐인
 * 운동을 «반복 패턴» 이라 하는 문장이 나왔고 말투·단위가 앱과 달랐다. 그 넷을 고쳤다.
 * <p>v3(2026-12-27): v2 는 그 넷을 없앤 대신 지난주와의 비교를 절반 넘게 빠뜨렸다. 비교의 방향을 반드시 말하게 했다.
 * <p>v4(2026-12-27): v3 는 여러 번 운동한 주까지 «이번 운동에서는» 이라고 썼다. 그 지시를 1번만 운동한 주에만 넣는다.
 * <p>v5(2026-12-29): 싱크로율이 없는 주(횟수만 세는 종목만 한 주)에도 방향을 말하라고 하고 있었다. 그때만 싱크로율 비교를 빼는 지시를
 * 덧붙인다. 다른 입력의 지시문은 v4 와 같다. v5 는 Gemini 로 재지 않았다.
 * 채점(v1~v4): loadtest/results/weekly-report-eval-2026-12-27
 *
 * <p>{@link #VERSION} 은 저장 행에 박힌다 — 프롬프트를 고치면 올린다. 같은 입력에 다른 문장이 나오는 이유를
 * 나중에 «프롬프트가 바뀌어서» 와 «모델이 흔들려서» 로 가를 수 있어야 한다(§10).
 */
public final class WeeklyReportPrompt {

    public static final String VERSION = "v5";

    /** 실측(loadtest/results/gemini-latency-2026-09-14)과 같은 값 — 낮을수록 같은 입력에 같은 문장. */
    public static final double TEMPERATURE = 0.2;

    static final String SYSTEM = """
            너는 스쿼트 운동 주간 리포트의 문장을 쓰는 보조자다. 반드시 한국어로만 쓴다.
            입력 JSON 의 숫자만 인용하고, 계산·추정·의학적 조언·없는 사실은 절대 쓰지 않는다.
            할 일 두 가지: (1) 지난주와 비교해 총 rep 수와 싱크로율이 각각 어느 쪽으로 달라졌는지 1~2문장 (2) 회차별 싱크로율 곡선의 모양 1문장.
            (1)은 «늘었어요·줄었어요·올랐어요·내려갔어요·같아요» 처럼 방향을 반드시 말한다. 이번 주 숫자만 나열하거나 두 주의 숫자를 늘어놓기만 하지 않는다.
            «지난주» 가 «기록 없음» 일 때만 (1) 대신 이번 주에 한 것을 쓴다. 이때는 지난주를 언급하거나 늘었다·새로 시작했다고 하지 않는다.
            (2)는 시작과 끝, 또는 가장 낮은 회차만 말한다. 회차마다 점수를 나열하지 않는다.
            «소폭»·«크게» 처럼 변화의 크기를 평가하지 않는다.
            말투는 «했어요»·«올랐어요» 같은 해요체로 통일한다. 싱크로율의 단위는 «점» 이다(%·포인트 금지).
            «템플릿 문장» 의 사실과 방향을 따르되, 문장을 그대로 옮기지 말고 자연스럽게 잇는다.
            출력은 JSON 하나: summary(문장들을 이은 한 문단, 3문장 이내), cited_metrics(인용한 숫자를 name→value 로).
            """;

    /** 이번 주에 1번만 운동했을 때만 덧붙인다 — 늘 주면 여러 번의 평균까지 «이번 운동» 이라 쓴다(v3 채점 50개 중 12개). */
    static final String SINGLE_SESSION_RULE = """
            이번 주에 1번만 운동했다. (2)는 «이번 운동에서는» 으로 한정하고, 패턴·반복·경향이라고 하지 않는다.
            """;

    /** 두 주 중 하나에 싱크로율이 없을 때만 덧붙인다 — 템플릿 문장도 이때는 싱크로율을 비교하지 않는다. */
    static final String NO_SYNC_COMPARISON_RULE = """
            싱크로율이 null 인 주가 있다. (1)에서 싱크로율은 지난주와 비교하지 않고 오르내렸다고 하지 않는다. 총 rep 수만 비교한다.
            """;

    /** 표준 JSON 스키마 — 출력 형식을 강제한다. 파싱 실패 = 검증 실패. */
    static final Map<String, Object> RESPONSE_SCHEMA = Map.of(
            "type", "object",
            "properties", Map.of(
                    "summary", Map.of("type", "string"),
                    "cited_metrics", Map.of(
                            "type", "array",
                            "items", Map.of(
                                    "type", "object",
                                    "properties", Map.of(
                                            "name", Map.of("type", "string"),
                                            "value", Map.of("type", "number")),
                                    "required", List.of("name", "value")))),
            "required", List.of("summary", "cited_metrics"));

    private static final ObjectMapper MAPPER = JacksonConfig.createMapper();

    private final String systemInstruction;
    private final String userText;
    private final Set<BigDecimal> allowedNumbers;

    private WeeklyReportPrompt(String systemInstruction, String userText, Set<BigDecimal> allowedNumbers) {
        this.systemInstruction = systemInstruction;
        this.userText = userText;
        this.allowedNumbers = allowedNumbers;
    }

    public static WeeklyReportPrompt from(WeeklySummaryResponseDto summary,
                                          List<RepCurvePointDto> repCurve,
                                          List<WorstRepFrequencyDto> worstDistribution) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("기간", summary.periodStart() + " ~ " + summary.periodEnd().minusDays(1));
        input.put("이번 주", totals(summary.thisWeek()));
        // 0 을 주면 모델이 «0 에서 3 으로 늘었다» 고 쓴다(v1 채점). 비교할 것이 없다는 사실을 그대로 준다.
        input.put("지난주", summary.lastWeek().isEmpty() ? "기록 없음" : totals(summary.lastWeek()));
        List<Map<String, Object>> curve = new ArrayList<>();
        for (RepCurvePointDto p : repCurve) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("회차", p.repNumber());
            row.put("평균 싱크로율", p.avgSyncRate());
            row.put("표본 수", p.sampleCount());
            curve.add(row);
        }
        input.put("회차별 평균 싱크로율(rep 곡선)", curve);
        List<Map<String, Object>> worst = new ArrayList<>();
        for (WorstRepFrequencyDto w : worstDistribution) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("회차", w.repNumber());
            row.put("가장 낮았던 세션 수", w.count());
            worst.add(row);
        }
        input.put("세션마다 가장 낮았던 회차의 분포", worst);
        input.put("템플릿 문장", summary.sentences());

        Set<BigDecimal> numbers = new HashSet<>();
        collectNumbers(input, numbers);
        // 템플릿 문장 속 숫자(규칙이 이미 계산해 «준» 값)도 인용 가능한 수다.
        summary.sentences().forEach(sentence -> numbers.addAll(WeeklyReportOutputValidator.numbersIn(sentence)));
        // 기간은 문자열로 줬지만 «9월 7일부터» 처럼 날짜를 인용할 수 있다 — 그 숫자까지 «입력에 있던 수» 로 친다.
        for (java.time.LocalDate d : List.of(summary.periodStart(), summary.periodEnd().minusDays(1))) {
            for (int v : new int[] {d.getYear(), d.getMonthValue(), d.getDayOfMonth()}) {
                numbers.add(WeeklyReportOutputValidator.normalize(BigDecimal.valueOf(v)));
            }
        }
        try {
            String system = summary.thisWeek().sessions() == 1 ? SYSTEM + SINGLE_SESSION_RULE : SYSTEM;
            // 지난주 기록이 아예 없으면 비교 자체를 하지 않으므로(SYSTEM) 덧붙이지 않는다.
            if (!summary.lastWeek().isEmpty()
                    && (summary.thisWeek().repWeightedSyncRate() == null || summary.lastWeek().repWeightedSyncRate() == null)) {
                system += NO_SYNC_COMPARISON_RULE;
            }
            return new WeeklyReportPrompt(system, MAPPER.writeValueAsString(input), Set.copyOf(numbers));
        } catch (JacksonException e) {
            throw new IllegalStateException("프롬프트 입력 직렬화 실패", e);
        }
    }

    private static Map<String, Object> totals(WeeklyTotalsDto t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("완료한 세션 수", t.sessions());
        m.put("총 rep 수", t.totalReps());
        m.put("싱크로율", t.repWeightedSyncRate());
        m.put("운동한 날 수", t.activeDays());
        return m;
    }

    /** 입력에 있는 숫자 전부(소수 3자리로 정규화) — 검증기가 «인용해도 되는 숫자» 로 쓴다. 기간 문자열은 숫자가 아니다. */
    private static void collectNumbers(Object o, Set<BigDecimal> acc) {
        if (o instanceof Map<?, ?> m) {
            m.values().forEach(v -> collectNumbers(v, acc));
        } else if (o instanceof List<?> l) {
            l.forEach(v -> collectNumbers(v, acc));
        } else if (o instanceof Number n && !(o instanceof Boolean)) {
            acc.add(WeeklyReportOutputValidator.normalize(new BigDecimal(n.toString())));
        }
    }

    public String systemInstruction() {
        return systemInstruction;
    }

    public String userText() {
        return userText;
    }

    public Map<String, Object> responseSchema() {
        return RESPONSE_SCHEMA;
    }

    public LlmRequest toRequest() {
        return new LlmRequest(systemInstruction, userText, RESPONSE_SCHEMA, TEMPERATURE);
    }

    public Set<BigDecimal> allowedNumbers() {
        return allowedNumbers;
    }
}
