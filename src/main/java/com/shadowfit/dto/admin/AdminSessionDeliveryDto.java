package com.shadowfit.dto.admin;

import com.shadowfit.model.exercise.DeliveryStage;
import com.shadowfit.model.exercise.SessionDelivery;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

@Schema(description = "최근 세션이 휴대폰에서 DB 까지 오는 동안 빠진 구간별 세션 수")
public record AdminSessionDeliveryDto(
        int days,
        @Schema(description = "빠진 것이 없는 세션") long ok,
        @Schema(description = "프레임이나 회차가 빠진 세션") long lost,
        @Schema(description = "비교할 숫자가 모자란 세션(옛 앱, 이어하기 등)") long unknown,
        @Schema(description = "휴대폰→AI 에서 빠진 세션") long phoneToAi,
        @Schema(description = "AI→백엔드에서 빠진 세션") long aiToBackend,
        @Schema(description = "백엔드→DB 에서 빠진 세션") long backendToDb,
        @Schema(description = "빠진 것이 있는 최근 세션") List<LostSession> recent
) {
    public record LostSession(
            Long sessionId,
            LocalDateTime comparedAt,
            Integer repsCounted,
            Integer repsSaved,
            @Schema(nullable = true) Integer framesMade,
            @Schema(nullable = true, description = "휴대폰→AI 에서 잃은 프레임. null = 모름") Integer framesLost,
            List<LostRep> lostReps
    ) {
        public static LostSession from(SessionDelivery d) {
            return new LostSession(d.getSessionId(), d.getComparedAt(), d.getRepsCounted(), d.getRepsSaved(),
                    d.getAppFramesMade(), d.getFramesLost(),
                    d.getLostReps() == null ? List.of() : Arrays.stream(d.getLostReps().split(",")).map(LostRep::parse).toList());
        }
    }

    public record LostRep(int repNumber, DeliveryStage stage) {
        static LostRep parse(String item) {
            String[] parts = item.split(":");
            return new LostRep(Integer.parseInt(parts[0]), DeliveryStage.valueOf(parts[1]));
        }
    }
}
