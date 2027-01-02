package com.shadowfit.service.exercise;

import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.global.observability.SessionMetrics;
import com.shadowfit.service.exercise.callback.PoseFrame;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@DisplayName("PoseDataValidationGate 테스트")
class PoseDataValidationGateTest {

    @Mock private SessionMetrics sessionMetrics;
    private PoseDataValidationGate gate;

    private static final Long SESSION_ID = 1L;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        gate = new PoseDataValidationGate(sessionMetrics);
    }

    @Test
    @DisplayName("정상 배치는 통과한다")
    void validBatch_passes() {
        List<PoseFrame> batch = List.of(frame(10.0, 70.0), frame(10.1, 70.0));

        assertThatCode(() -> gate.validate(SESSION_ID, batch)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("저장된 형식의 표본은 경고하지 않는다 — null 좌표도 정상 경로의 값이다")
    void knownShape_isSilent() throws Exception {
        String sample = sample();
        String withNull = sample.replaceFirst("\"x\":[-0-9.]+", "\"x\":null");
        assertThat(withNull).isNotEqualTo(sample);

        gate.warnMalformedJoints(SESSION_ID, List.of(joints(sample), joints(withNull)));

        verifyNoInteractions(sessionMetrics);
    }

    @Test
    @DisplayName("모양이 다르면 거부하지 않고 이유만 센다")
    void malformedShape_isCountedNotRejected() throws Exception {
        String s = sample();
        String oneMissing = s.substring(0, s.lastIndexOf(",{")) + "]";
        Map<String, String> cases = Map.of(
                s.replace("\"x\":", "\"px\":"), "field",
                s.replaceAll("\"x\":([-0-9.]+)", "\"x\":\"$1\""), "field",
                oneMissing, "joints",
                s.replace("\"index\":25", "\"index\":24"), "joints",
                "{\"landmarks\":" + s + "}", "not_array",
                s.substring(0, s.length() / 2), "not_json",
                "", "not_array");

        cases.forEach((json, reason) -> {
            reset(sessionMetrics);
            gate.warnMalformedJoints(SESSION_ID, List.of(joints(json), joints(json)));
            verify(sessionMetrics).poseJointsMalformed(reason); // 프레임이 둘이어도 배치당 한 번
        });
    }

    private static String sample() throws Exception {
        return Files.readString(Path.of("..", "samples", "pose-json", "user-frame.json")).strip();
    }

    private static PoseFrame joints(String json) {
        return PoseFrame.builder().jointCoordinates(json).build();
    }

    @Test
    @DisplayName("배치 크기가 상한(1000)을 넘으면 거부한다")
    void batchTooLarge_rejects() {
        List<PoseFrame> batch = new ArrayList<>();
        for (int i = 0; i < 1001; i++) {
            batch.add(frame(i / 10.0, 70.0));
        }

        assertThatThrownBy(() -> gate.validate(SESSION_ID, batch))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.DATA_INTEGRITY_VIOLATION);
        verify(sessionMetrics).poseBatchInvalid("batch_size");
    }

    @Test
    @DisplayName("sync_rate가 음수면 거부한다")
    void negativeSyncRate_rejects() {
        List<PoseFrame> batch = List.of(frame(1.0, -5.0));

        assertThatThrownBy(() -> gate.validate(SESSION_ID, batch))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.DATA_INTEGRITY_VIOLATION);
        verify(sessionMetrics).poseBatchInvalid("sync_rate_range");
    }

    @Test
    @DisplayName("sync_rate가 100을 넘으면 거부한다 — 0~1 스케일이 아니라 0~100 스케일이다")
    void syncRateOver100_rejects() {
        List<PoseFrame> batch = List.of(frame(1.0, 100.1));

        assertThatThrownBy(() -> gate.validate(SESSION_ID, batch))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.DATA_INTEGRITY_VIOLATION);
        verify(sessionMetrics).poseBatchInvalid("sync_rate_range");
    }

    @Test
    @DisplayName("sync_rate 경계값(0, 100)은 통과한다")
    void syncRateBoundaries_pass() {
        List<PoseFrame> batch = List.of(frame(1.0, 0.0), frame(1.1, 100.0));

        assertThatCode(() -> gate.validate(SESSION_ID, batch)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("timestamp_sec이 음수면 거부한다")
    void negativeTimestamp_rejects() {
        List<PoseFrame> batch = List.of(frame(-1.0, 70.0));

        assertThatThrownBy(() -> gate.validate(SESSION_ID, batch))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.DATA_INTEGRITY_VIOLATION);
        verify(sessionMetrics).poseBatchInvalid("timestamp_range");
    }

    @Test
    @DisplayName("timestamp_sec이 상한(6시간)을 넘으면 거부한다")
    void timestampOverMax_rejects() {
        List<PoseFrame> batch = List.of(frame(PoseDataValidationGate.MAX_TIMESTAMP_SEC + 0.1, 70.0));

        assertThatThrownBy(() -> gate.validate(SESSION_ID, batch))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.DATA_INTEGRITY_VIOLATION);
        verify(sessionMetrics).poseBatchInvalid("timestamp_range");
    }

    @Test
    @DisplayName("timestamp_sec 경계값(0, 상한)은 통과한다")
    void timestampBoundaries_pass() {
        List<PoseFrame> batch = List.of(frame(0.0, 70.0), frame(3600.1, 70.0), frame(PoseDataValidationGate.MAX_TIMESTAMP_SEC, 70.0));

        assertThatCode(() -> gate.validate(SESSION_ID, batch)).doesNotThrowAnyException();
    }

    private static PoseFrame frame(double timestampSec, double syncRate) {
        return PoseFrame.builder()
                .timestampSec(timestampSec)
                .jointCoordinates("{}")
                .syncRate(syncRate)
                .repNumber(0)
                .smoothedKneeAngle(0.0)
                .feedbackMessage("ok")
                .build();
    }
}
