package com.shadowfit.service;

import com.shadowfit.dto.report.weekly.RepCurvePointDto;
import com.shadowfit.dto.report.weekly.WeeklySummaryResponseDto;
import com.shadowfit.dto.report.weekly.WeeklyTotalsDto;
import com.shadowfit.dto.report.weekly.WorstRepFrequencyDto;
import com.shadowfit.model.notification.NotificationType;
import com.shadowfit.service.notification.push.ExpoPushClient;
import com.shadowfit.service.notification.push.ExpoPushProperties;
import com.shadowfit.service.notification.push.PushDispatchService;
import com.shadowfit.service.notification.push.PushDispatchStore;
import com.shadowfit.service.notification.push.PushTarget;
import com.shadowfit.service.llm.GeminiClient;
import com.shadowfit.service.llm.GeminiProperties;
import com.shadowfit.service.recordquestion.RecordQuestionPrompt;
import com.shadowfit.service.report.llm.WeeklyReportPrompt;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.anything;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * 외부 회사로 나가는 HTTP 본문의 칸을 고정한다(#1513). 칸이 늘면 실패한다 — docs/legal/external-processors.md 와
 * 처리방침 5절을 먼저 고친 뒤 여기를 고친다. 실제 업체에는 보내지 않는다.
 */
@DisplayName("외부로 나가는 값 — 문서에 적은 칸만 나간다")
class OutboundPayloadTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final AtomicReference<String> sent = new AtomicReference<>();

    @Test
    @DisplayName("Gemini — 기간과 집계 숫자, 규칙이 만든 문장뿐. 회원을 가리키는 칸이 없다")
    void gemini() {
        answerWith("{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"{}\"}]},\"finishReason\":\"STOP\"}]}");
        GeminiProperties properties = new GeminiProperties();
        properties.setApiKey("test-key");
        WeeklyTotalsDto totals = new WeeklyTotalsDto(4, 58, new BigDecimal("71.4"), new BigDecimal("72.9"), 3);
        LocalDate monday = LocalDate.of(2026, 12, 14);
        WeeklyReportPrompt prompt = WeeklyReportPrompt.from(
                new WeeklySummaryResponseDto(monday, monday.plusDays(7), totals, totals, List.of("총 58회 했어요.")),
                List.of(new RepCurvePointDto(1, new BigDecimal("78.2"), 4)), List.of(new WorstRepFrequencyDto(4, 2)));

        new GeminiClient(builder.build(), properties, CircuitBreakerRegistry.ofDefaults())
                .generate(prompt.toRequest());

        JsonNode body = mapper.readTree(sent.get());
        assertThat(body.propertyNames()).containsExactlyInAnyOrder("systemInstruction", "contents", "generationConfig");
        assertThat(body.at("/generationConfig/responseSchema/properties/cited_metrics/items/type").asString()).isEqualTo("OBJECT");
        JsonNode input = mapper.readTree(body.at("/contents/0/parts/0/text").asString());
        assertThat(input.propertyNames()).containsExactlyInAnyOrder(
                "기간", "이번 주", "지난주", "회차별 평균 싱크로율(rep 곡선)", "세션마다 가장 낮았던 회차의 분포", "템플릿 문장");
        assertThat(input.get("이번 주").propertyNames())
                .containsExactlyInAnyOrder("완료한 세션 수", "총 rep 수", "싱크로율", "운동한 날 수");
        assertThat(input.at("/회차별 평균 싱크로율(rep 곡선)/0").propertyNames())
                .containsExactlyInAnyOrder("회차", "평균 싱크로율", "표본 수");
    }

    @Test
    @DisplayName("Gemini, 내 기록에 묻기 — 회원이 쓴 질문 한 줄뿐. 운동 기록도 회원을 가리키는 칸도 없다")
    void geminiRecordQuestion() {
        answerWith("{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"{}\"}]},\"finishReason\":\"STOP\"}]}");
        GeminiProperties properties = new GeminiProperties();
        properties.setApiKey("test-key");

        new GeminiClient(builder.build(), properties, CircuitBreakerRegistry.ofDefaults())
                .generate(RecordQuestionPrompt.request("이번 주에 몇 번 했어?"));

        JsonNode body = mapper.readTree(sent.get());
        assertThat(body.propertyNames()).containsExactlyInAnyOrder("systemInstruction", "contents", "generationConfig");
        JsonNode input = mapper.readTree(body.at("/contents/0/parts/0/text").asString());
        assertThat(input.propertyNames()).containsExactly("질문");
        assertThat(input.get("질문").asString()).isEqualTo("이번 주에 몇 번 했어?");
    }

    @Test
    @DisplayName("Expo — 푸시 토큰, 제목, 문구(보낸 사람 닉네임·응원 글), 알림 번호와 종류뿐")
    void expo() {
        answerWith("{\"data\":[{\"status\":\"ok\",\"id\":\"x\"}]}");
        PushDispatchStore store = mock(PushDispatchStore.class);
        when(store.load(7L)).thenReturn(Optional.of(
                new PushTarget(7L, NotificationType.CHEER, "보낸이", "힘내요", List.of("ExponentPushToken[a]"))));

        new PushDispatchService(store, new ExpoPushClient(builder.build(), new ExpoPushProperties(),
                CircuitBreakerRegistry.ofDefaults())).dispatch(7L);

        JsonNode message = mapper.readTree(sent.get()).get(0);
        assertThat(message.propertyNames()).containsExactlyInAnyOrder("to", "title", "body", "data", "sound");
        assertThat(message.get("data").propertyNames()).containsExactlyInAnyOrder("notificationId", "type");
        assertThat(message.get("body").asString()).isEqualTo("보낸이님이 응원을 보냈어요: 힘내요");
    }

    private void answerWith(String json) {
        server.expect(anything()).andRespond(request -> {
            sent.set(((MockClientHttpRequest) request).getBodyAsString());
            return withSuccess(json, MediaType.APPLICATION_JSON).createResponse(request);
        });
    }
}
