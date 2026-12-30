package com.shadowfit.dto.onboarding;

import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.SelectedPersona;
import com.shadowfit.model.member.WorkoutLevel;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;

@Data
@Getter
@Builder
@AllArgsConstructor
@NoArgsConstructor
@Schema(description = "온보딩 멤버 정보 조회 res dto")
public class OnboardingDto {
    @Schema(description = "시스템 고유 번호 (PK)", example = "1", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long id;

    @Schema(description = "사용자 계정 아이디 (표시용)", example = "shadow_runner", requiredMode = Schema.RequiredMode.REQUIRED)
    private String username;

    @Schema(description = "선택한 운동 페르소나", example = "DIET", requiredMode = Schema.RequiredMode.REQUIRED)
    private SelectedPersona selectedPersona;

    @Schema(nullable = true, description = "현재 운동 숙련도. 온보딩 전이거나 건강정보 동의를 거뒀으면 null", example = "BEGINNER")
    private WorkoutLevel workoutLevel;

    @Schema(nullable = true, description = "신장 (cm)", example = "178.5")
    private Double height;

    @Schema(nullable = true, description = "체중 (kg)", example = "72.3")
    private Double weight;

    @Schema(nullable = true, description = "선택한 기준 영상 유튜브 URL", example = "https://www.youtube.com/watch?v=q6hBSSis_60")
    private String preferredUrl;

    @Schema(description = "온보딩을 마친 적이 있는가. 건강정보 동의를 거둬 키·몸무게가 비어도 true 다", requiredMode = Schema.RequiredMode.REQUIRED)
    private boolean onboardingCompleted;

    public static OnboardingDto fromEntity(Member member){
        return OnboardingDto.builder()
                .id(member.getId())
                .username(member.getUsername())
                .selectedPersona(member.getSelectedPersona())
                .workoutLevel(member.getWorkoutLevel())
                .height(member.getHeight())
                .weight(member.getWeight())
                .preferredUrl(member.getPreferredUrl())
                .onboardingCompleted(member.isOnboardingCompleted())
                .build();
    }
}