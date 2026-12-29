package com.shadowfit.service.report;

import com.shadowfit.model.exercise.ExerciseReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 관절 좌표 JSON 표본({@code samples/pose-json/}, #1445)을 백엔드가 읽는지 본다. 형식은 docs/23-pose-json-format.md.
 * AI 서버·앱의 시험도 같은 파일을 읽는다.
 */
class PoseJsonSamplesTest {

    private static final Path SAMPLES = Path.of("..", "samples", "pose-json");

    @Test
    @DisplayName("옛 형식을 포함한 모든 표본에서 무릎각을 잰다")
    void readsEverySample() throws IOException {
        List<Path> files;
        try (Stream<Path> stream = Files.list(SAMPLES)) {
            files = stream.filter(p -> p.toString().endsWith(".json")).sorted().toList();
        }
        assertThat(files).hasSizeGreaterThanOrEqualTo(4);
        for (Path file : files) {
            ExerciseReference row = ExerciseReference.builder().jointCoordinates(Files.readString(file)).build();
            ReferenceDepth.Result result = ReferenceDepth.measure(List.of(row), JsonMapper.builder().build());
            assertThat(result.minKneeDeg()).as(file.getFileName().toString()).isNotNull().isBetween(0.0, 180.0);
        }
    }
}
