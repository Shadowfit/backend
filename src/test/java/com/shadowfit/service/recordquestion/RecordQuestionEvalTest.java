package com.shadowfit.service.recordquestion;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.shadowfit.service.llm.GeminiClient;
import com.shadowfit.service.llm.GeminiProperties;
import com.shadowfit.service.llm.LlmClient;
import com.shadowfit.service.llm.LlmResult;
import com.shadowfit.service.llm.LlmTransportException;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * 평가 질문 묶음({@code record-question/eval.json}) — 회원 데이터가 아니라 지어낸 질문이다.
 *
 * <pre>GEMINI_API_KEY=... RECORD_QUESTION_EVAL=true ./gradlew test --rerun --tests '*RecordQuestionEvalTest'</pre>
 */
@DisplayName("내 기록에 묻기 — 평가 질문 묶음")
class RecordQuestionEvalTest {

    private static final int ROUNDS = 3; // Claude 선택(사용자 미확정)
    private static final Duration GAP = Duration.ofSeconds(4);

    private final ObjectMapper mapper = JsonMapper.builder().build();

    record Case(String question, QuestionTool tool, QuestionPeriod period) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Row(int round, String question, String expected, String actual, boolean correct, boolean sent,
               String model, Long latencyMs, Long costMicroUsd, String error) {
    }

    @Test
    @DisplayName("묶음이 모든 도구와 기간을 다루고, 낱말로 거르는 건강 질문은 모두 정답도 HEALTH 다")
    void casesAreSound() throws Exception {
        List<Case> cases = cases();
        assertThat(cases).extracting(Case::tool).contains(QuestionTool.values());
        assertThat(cases).filteredOn(c -> c.tool().refusal == null).extracting(Case::period)
                .doesNotContainNull().contains(QuestionPeriod.values());
        assertThat(cases).filteredOn(c -> RecordQuestionPrompt.mentionsHealth(c.question()))
                .isNotEmpty().allMatch(c -> c.tool() == QuestionTool.HEALTH);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "RECORD_QUESTION_EVAL", matches = "true")
    @DisplayName("실제 모델로 정답률·응답 시간·비용을 잰다 (손으로만)")
    void measure() throws Exception {
        GeminiProperties properties = new GeminiProperties();
        properties.setApiKey(System.getenv("GEMINI_API_KEY"));
        assertThat(properties.isEnabled()).as("GEMINI_API_KEY 가 비어 있다").isTrue();
        SimpleClientHttpRequestFactory http = new SimpleClientHttpRequestFactory();
        http.setConnectTimeout(Duration.ofSeconds(properties.getTimeoutSeconds()));
        http.setReadTimeout(Duration.ofSeconds(properties.getTimeoutSeconds()));
        LlmClient client = new GeminiClient(RestClient.builder().requestFactory(http).build(), properties,
                CircuitBreakerRegistry.ofDefaults());

        Path file = Path.of("..", "loadtest", "results", "record-question-eval-" + LocalDate.now(), "raw.jsonl");
        Files.createDirectories(file.getParent());
        List<Row> rows = new ArrayList<>();
        for (int round = 1; round <= ROUNDS; round++) {
            for (Case c : cases()) {
                Row row = ask(client, c, round);
                rows.add(row);
                Files.writeString(file, mapper.writeValueAsString(row) + "\n", StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                if (row.sent()) {
                    Thread.sleep(GAP);
                }
            }
        }
        long correct = rows.stream().filter(Row::correct).count();
        System.out.printf("정답 %d/%d%n", correct, rows.size());
        rows.stream().filter(r -> !r.correct()).forEach(r -> System.out.println("틀림: " + r));
        assertThat(rows).as("답을 못 받은 질문이 있으면 정답률이 아니다").allMatch(r -> r.error() == null);
    }

    private static Row ask(LlmClient client, Case c, int round) {
        String expected = name(c.tool(), c.period());
        if (RecordQuestionPrompt.mentionsHealth(c.question())) {
            return new Row(round, c.question(), expected, "HEALTH", c.tool() == QuestionTool.HEALTH, false, null, null, null, null);
        }
        long start = System.nanoTime();
        try {
            LlmResult result = client.generate(RecordQuestionPrompt.request(c.question()));
            long latency = Duration.ofNanos(System.nanoTime() - start).toMillis();
            String actual = RecordQuestionPrompt.parse(result.text()).map(x -> name(x.tool(), x.period())).orElse("읽을 수 없음");
            return new Row(round, c.question(), expected, actual, expected.equals(actual), true, result.model(), latency,
                    client.costMicroUsd(result), null);
        } catch (LlmTransportException e) {
            return new Row(round, c.question(), expected, null, false, true, null, null, null, e.getMessage());
        }
    }

    /** 답하지 않는 질문은 기간이 맞는지 보지 않는다. */
    private static String name(QuestionTool tool, QuestionPeriod period) {
        return tool.refusal == null ? tool + "/" + period : tool.name();
    }

    private List<Case> cases() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/record-question/eval.json")) {
            return List.of(mapper.readValue(in, Case[].class));
        }
    }
}
