package com.shadowfit.global.config;

import com.shadowfit.global.error.ErrorCode;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.info.Info;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

@Configuration
public class SwaggerConfig {
    @Bean
    @Primary
    public OpenAPI customOpenAPI() {
        return new OpenAPI()
                .info(new Info()
                        .title("HoPT 백엔드 명세서")
                        .description(generateErrorCodeTable()) // 에러 코드 표 주입
                        .version("1.0.0"));
    }

    /**
     * 응답에만 쓰이는 스키마는 모든 속성을 필수로 표시한다.
     *
     * <p>Jackson 기본 설정(default-property-inclusion 없음 = ALWAYS)은 값이 null 이어도 키를 쓴다. 그래서 응답 JSON 에
     * «키가 없는» 경우는 없고, 스펙의 선택 속성(?)은 사실과 다르다 — 앱 타입(api.gen.ts)이 모든 필드를 «없을 수도 있음»
     * 으로 받으면 쓰는 쪽마다 쓸모없는 검사가 생긴다. null 이 올 수 있는 필드는 DTO 에 {@code @Schema(nullable = true)} 로
     * 따로 표시한다.
     *
     * <p>요청 본문에 쓰이는 스키마는 건드리지 않는다 — 클라이언트가 보내지 않아도 되는 필드가 있고, 필수는
     * {@code @NotNull} 등 검증 애너테이션에서 이미 나온다. 요청·응답 양쪽에 쓰이는 스키마도 건드리지 않는다.
     */
    @Bean
    public OpenApiCustomizer responseSchemasRequireAllProperties() {
        return openApi -> {
            Map<String, Schema> schemas = openApi.getComponents() == null ? null : openApi.getComponents().getSchemas();
            if (schemas == null || openApi.getPaths() == null) return;

            Set<String> fromResponses = new HashSet<>();
            Set<String> fromRequests = new HashSet<>();
            openApi.getPaths().values().forEach(path -> path.readOperations().forEach(op -> {
                collectResponseRefs(op, fromResponses);
                if (op.getRequestBody() != null) collectContentRefs(op.getRequestBody().getContent(), fromRequests);
                if (op.getParameters() != null) op.getParameters().forEach(p -> collectSchemaRefs(p.getSchema(), fromRequests));
            }));
            close(fromResponses, schemas);
            close(fromRequests, schemas);

            for (String name : fromResponses) {
                if (fromRequests.contains(name)) continue;
                Schema<?> s = schemas.get(name);
                if (s == null || s.getProperties() == null || s.getProperties().isEmpty()) continue;
                s.setRequired(new ArrayList<>(new TreeSet<>(s.getProperties().keySet())));
            }
        };
    }

    private static void collectResponseRefs(Operation op, Set<String> out) {
        if (op.getResponses() == null) return;
        op.getResponses().values().forEach(r -> collectContentRefs(r.getContent(), out));
    }

    private static void collectContentRefs(Content content, Set<String> out) {
        if (content == null) return;
        content.values().forEach(mt -> collectSchemaRefs(mt.getSchema(), out));
    }

    /** 한 스키마 안의 $ref 이름을 모은다(배열 items·additionalProperties·allOf 등 포함). */
    @SuppressWarnings("rawtypes")
    private static void collectSchemaRefs(Schema schema, Set<String> out) {
        if (schema == null) return;
        Deque<Schema> stack = new ArrayDeque<>();
        stack.push(schema);
        while (!stack.isEmpty()) {
            Schema s = stack.pop();
            if (s.get$ref() != null) out.add(s.get$ref().substring(s.get$ref().lastIndexOf('/') + 1));
            if (s.getItems() != null) stack.push(s.getItems());
            if (s.getAdditionalProperties() instanceof Schema ap) stack.push(ap);
            if (s.getProperties() != null) ((Map<String, Schema>) s.getProperties()).values().forEach(stack::push);
            if (s.getAllOf() != null) ((java.util.List<Schema>) s.getAllOf()).forEach(stack::push);
            if (s.getOneOf() != null) ((java.util.List<Schema>) s.getOneOf()).forEach(stack::push);
            if (s.getAnyOf() != null) ((java.util.List<Schema>) s.getAnyOf()).forEach(stack::push);
        }
    }

    /** 이름 집합을 그 스키마들이 참조하는 스키마까지 넓힌다. */
    @SuppressWarnings("rawtypes")
    private static void close(Set<String> names, Map<String, Schema> schemas) {
        Deque<String> todo = new ArrayDeque<>(names);
        while (!todo.isEmpty()) {
            Schema s = schemas.get(todo.pop());
            Set<String> found = new HashSet<>();
            collectSchemaRefs(s, found);
            for (String f : found) if (names.add(f)) todo.push(f);
        }
    }

    private String generateErrorCodeTable() {
        return "## 공통 에러 코드\n" +
                "| Status | Code | Message |\n" +
                "| :--- | :--- | :--- |\n" +
                Arrays.stream(ErrorCode.values())
                        .map(error -> String.format("| %d | %s | %s |",
                                error.getStatus(),
                                error.getCode(),
                                error.getMessage()))
                        .collect(Collectors.joining("\n"));
    }
}
