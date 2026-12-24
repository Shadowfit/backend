package com.shadowfit.dto.onboarding;

import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.PositiveOrZero;
import com.shadowfit.model.member.SelectedPersona;
import com.shadowfit.model.member.WorkoutLevel;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;

@Data
@Getter
@Builder
@AllArgsConstructor
@NoArgsConstructor
@Schema(description = "온보딩 멤버 정보 수정 req dto")
public class OnboardingRequestDto {

    // 온보딩은 단계별로 나눠 부분 저장되므로(OnboardingService.updateOnboarding 참고) 이 넷은
    // 요청 1건 기준으로는 전부 선택값 — REQUIRED 표기는 실제 동작과 맞지 않아 제거함.
    @Schema(description = "목표 페르소나 설정", example = "ADVANCED")
    private SelectedPersona selectedPersona;

    @Schema(description = "나의 운동 레벨", example = "STARTER")
    private WorkoutLevel workoutLevel;

    @Schema(description = "키 (cm 단위)", example = "180.0")
    // 상한은 DB 열 DECIMAL(5,1) 이 담는 값 — 넘으면 500 이었다(계약 시험이 찾음, 2026-12-24). 몸무게도 같다.
    @PositiveOrZero @DecimalMax("9999.9")
    private Double height;

    @Schema(description = "몸무게 (kg 단위)", example = "75.5")
    @PositiveOrZero @DecimalMax("9999.9")
    private Double weight;

    @Schema(description = "선택한 스쿼트 기준 영상 URL", example = "https://www.youtube.com/watch?v=q6hBSSis_60")
    @Size(max = 500) // DB 열 길이(V1)
    private String preferredUrl;
}
