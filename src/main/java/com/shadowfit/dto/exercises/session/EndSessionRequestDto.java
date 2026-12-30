package com.shadowfit.dto.exercises.session;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 종료 요청에 앱이 함께 보내는 프레임 수(#1454). 본문은 없어도 된다 — 옛 앱과, 앱을 껐다 켜 숫자를 잃은 세션은 보내지 않는다.
 * 값이 이상해도 종료를 막지 않고 «모름» 으로 둔다.
 */
public record EndSessionRequestDto(
        @Schema(description = "보내려고 만든 프레임 수") Integer framesMade,
        @Schema(description = "그중 일부러 버린 수(일시정지·종료 때 남은 것, AI 배정 전에 보낸 것)") Integer framesDiscarded,
        @Schema(description = "멈추거나 끝낼 때 보내던 중이라 닿았는지 모르는 수") Integer framesUncertain
) {
    private static final int MAX_FRAMES = 10_000_000;

    public boolean usable() {
        return inRange(framesMade) && inRange(framesDiscarded) && inRange(framesUncertain)
                && framesDiscarded + framesUncertain <= framesMade;
    }

    private static boolean inRange(Integer n) {
        return n != null && n >= 0 && n <= MAX_FRAMES;
    }
}
