package com.shadowfit.contract;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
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
 * 그다음 {@code cd frontend && npm run gen:api}, {@code cd admin-web && npm run gen:api} 로 타입도 다시 만든다.
 *
 * <p>운영에서는 springdoc 이 꺼져 있다(application.yml) — 여기서만 켠다. {@code servers} 는 시험 환경 주소라 뺀다.
 * 키를 정렬해 써서 실행마다 순서가 바뀌지 않게 한다.
 */
@SpringBootTest(properties = "springdoc.api-docs.enabled=true")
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

        ObjectMapper mapper = new ObjectMapper()
                .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                .enable(SerializationFeature.INDENT_OUTPUT);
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
                        + "com.shadowfit.contract.OpenApiContractTest 로 다시 만들고, 앱·관리자 웹에서 npm run gen:api 를 돌려 같은 PR 에 넣는다")
                .isEqualTo(generated);
    }
}
