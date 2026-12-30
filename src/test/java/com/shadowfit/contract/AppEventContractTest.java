package com.shadowfit.contract;

import com.shadowfit.model.appevent.AppEventName;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/** 서버가 받는 이벤트가 {@code api/app-events.json} 과 같은지 본다(#1452). 앱 타입도 같은 파일에서 만든다. */
@DisplayName("앱 이벤트 목록(api/app-events.json)")
class AppEventContractTest {

    @Test
    @DisplayName("이름, 값, detail 이 서버의 목록과 같다")
    void sameAsServer() throws Exception {
        JsonNode events = new ObjectMapper().readTree(Files.readString(Path.of("..", "api", "app-events.json"))).get("events");
        Set<String> server = new TreeSet<>();
        for (AppEventName n : AppEventName.values()) {
            server.add(n.wireName());
        }
        assertThat(new TreeSet<>(events.propertyNames())).isEqualTo(server);
        for (AppEventName n : AppEventName.values()) {
            JsonNode value = events.get(n.wireName()).get("value");
            AppEventName.ValueKind kind = value == null ? AppEventName.ValueKind.NONE
                    : value.isArray() ? AppEventName.ValueKind.CHOICE : AppEventName.ValueKind.NUMBER;
            assertThat(n.kind()).as(n.wireName()).isEqualTo(kind);
            assertThat(n.choices()).as(n.wireName()).isEqualTo(words(value));
            assertThat(n.details()).as(n.wireName()).isEqualTo(words(events.get(n.wireName()).get("detail")));
        }
    }

    private static Set<String> words(JsonNode node) {
        Set<String> out = new HashSet<>();
        if (node != null && node.isArray()) {
            node.forEach(v -> out.add(v.asString()));
        }
        return out;
    }
}
