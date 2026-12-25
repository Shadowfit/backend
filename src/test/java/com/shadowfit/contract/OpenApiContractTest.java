package com.shadowfit.contract;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * REST API 계약 — 저장소 루트 {@code api/openapi.json} 이 지금 코드와 같은지 본다
 * (자동화 후보 §2-8, docs/decisions/automation-and-data-pipeline-candidates.md).
 *
 * <p>gRPC 는 {@code proto/} 한 벌에서 만들고 CI 가 재생성 뒤 diff 로 어긋남을 막는다(#726). REST 는 그런 기준
 * 파일이 없어서 앱·관리자 웹이 타입을 손으로 썼고, 백엔드 DTO 가 바뀌어도 아무 검사도 실패하지 않았다.
 * 이 시험이 그 기준 파일을 지킨다 — 앱({@code frontend/types/api.gen.ts})과 관리자 웹은 이 파일에서 타입을 만든다.
 *
 * <p>컨트롤러·DTO 를 바꿔 이 시험이 실패하면 파일을 다시 만들어 같은 PR 에 넣는다:
 * <pre>  OPENAPI_UPDATE=1 ./gradlew :backend:test --tests com.shadowfit.contract.OpenApiContractTest</pre>
 * 그다음 {@code cd tools/api-types && npm ci && npm run gen} 으로 앱·관리자 웹 타입도 다시 만든다.
 *
 * <p>운영에서는 springdoc 이 꺼져 있다(main 의 application.yml). 시험은 src/test/resources/application.yml 이 그 파일을
 * 대신하고 springdoc 설정이 없어 기본값(켜짐)이다. 🔴 {@code @SpringBootTest(properties=...)} 로 켜지 말 것 — 설정이
 * 다르면 Spring 컨텍스트가 하나 더 뜨고, 시험 H2 는 이름이 같은 공유 DB 에 create-drop 이라 다른 시험의 테이블을
 * 지운다(2026-12-09 CI 에서 DailyLogServiceConcurrencyTest 3건이 «테이블 없음» 으로 실패). 다른 통합 시험과 같은
 * {@code @SpringBootTest + @AutoConfigureMockMvc} 컨텍스트를 함께 쓴다. {@code servers} 는 시험 환경 주소라 뺀다.
 * 키를 정렬해 써서 실행마다 순서가 바뀌지 않게 한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@DisplayName("REST API 계약(api/openapi.json)")
class OpenApiContractTest {

    private static final Path COMMITTED = Path.of("..", "api", "openapi.json");

    @Autowired private MockMvc mockMvc;

    @Test
    @DisplayName("api/openapi.json 이 지금 컨트롤러·DTO 와 같다")
    void committedSpecMatchesCode() throws Exception {
        String raw = mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        ObjectMapper mapper = JsonMapper.builderWithJackson2Defaults()
                .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                .enable(SerializationFeature.INDENT_OUTPUT)
                .build();
        @SuppressWarnings("unchecked")
        Map<String, Object> spec = mapper.readValue(raw, Map.class);
        spec.remove("servers");
        String generated = mapper.writeValueAsString(spec).replace("\r\n", "\n") + "\n";

        if ("1".equals(System.getenv("OPENAPI_UPDATE"))) {
            Files.createDirectories(COMMITTED.getParent());
            Files.writeString(COMMITTED, generated, StandardCharsets.UTF_8);
            return;
        }

        assertThat(Files.exists(COMMITTED))
                .as("api/openapi.json 이 없다 — OPENAPI_UPDATE=1 로 이 시험을 한 번 돌려 만든다")
                .isTrue();
        String committed = Files.readString(COMMITTED, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertThat(committed)
                .as("api/openapi.json 이 코드와 다르다. OPENAPI_UPDATE=1 ./gradlew :backend:test --tests "
                        + "com.shadowfit.contract.OpenApiContractTest 로 다시 만들고, tools/api-types 에서 npm run gen 을 돌려 같은 PR 에 넣는다")
                .isEqualTo(generated);
    }
}
