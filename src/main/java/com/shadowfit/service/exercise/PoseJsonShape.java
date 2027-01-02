package com.shadowfit.service.exercise;

import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.json.JsonMapper;

/**
 * 사용자 프레임의 {@code joint_coordinates} 가 정한 모양인지 본다 (#1445). 형식은 docs/23-pose-json-format.md.
 *
 * <p>트리로 읽지 않고 토큰만 훑는다 — 회차마다 도는 자리이고 메모리를 1/25 만 쓴다(loadtest/results/pose-json-check-2027-01-02).
 */
final class PoseJsonShape {

    private static final int JOINTS = 33;
    private static final long ALL_JOINTS = (1L << JOINTS) - 1;
    private static final int ALL_FIELDS = 0b11111;
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private PoseJsonShape() {
    }

    /**
     * @return 맞으면 null, 아니면 지표 태그로 쓸 이유 — {@code not_json}(JSON 이 아님) · {@code not_array}(관절 객체의 배열이 아님) ·
     *         {@code field}(값이 없거나 숫자가 아님) · {@code joints}(0~32번이 한 번씩 있지 않음)
     */
    static String problem(String json) {
        try (JsonParser p = MAPPER.createParser(json)) {
            if (p.nextToken() != JsonToken.START_ARRAY) {
                return "not_array";
            }
            long joints = 0;
            for (JsonToken t = p.nextToken(); t != JsonToken.END_ARRAY; t = p.nextToken()) {
                if (t != JsonToken.START_OBJECT) {
                    return "not_array";
                }
                int index = -1;
                int fields = 0;
                while (p.nextToken() != JsonToken.END_OBJECT) {
                    int field = switch (p.currentName()) {
                        case "index" -> 1;
                        case "x" -> 2;
                        case "y" -> 4;
                        case "z" -> 8;
                        case "visibility" -> 16;
                        default -> 0;
                    };
                    JsonToken value = p.nextToken();
                    if (field == 0) {
                        p.skipChildren(); // 모르는 이름은 새 형식일 수 있어 넘어간다
                        continue;
                    }
                    if (field == 1) {
                        if (value != JsonToken.VALUE_NUMBER_INT) {
                            return "field";
                        }
                        index = p.getIntValue();
                    } else if (!value.isNumeric() && value != JsonToken.VALUE_NULL) { // null 은 AI 서버가 NaN 을 바꿔 쓴 값
                        return "field";
                    }
                    fields |= field;
                }
                if (fields != ALL_FIELDS) {
                    return "field";
                }
                if (index < 0 || index >= JOINTS || (joints & (1L << index)) != 0) {
                    return "joints";
                }
                joints |= 1L << index;
            }
            return joints == ALL_JOINTS ? null : "joints";
        } catch (JacksonException e) {
            return "not_json";
        }
    }
}
