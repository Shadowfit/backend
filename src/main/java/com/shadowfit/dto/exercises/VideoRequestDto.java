package com.shadowfit.dto.exercises;

import com.shadowfit.model.exercise.PoseInputSource;
import com.shadowfit.model.exercise.SquatDepthMode;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@AllArgsConstructor
@NoArgsConstructor
@Builder
@Schema(description = "운동세션 시작 req dto(앱->스프링)")
public class VideoRequestDto {
    /**
     * ⚠️ 2026-08-10 추가(이슈 #178): {@code @Schema(requiredMode = REQUIRED)} 는 <b>Swagger 문서에만</b>
     * 반영된다 — 런타임 검증과 무관하다. 즉 "필수" 라고 문서에 적혀 있는데 서버는 강제하지 않고 있었다.
     *
     * <p>없으면 404 가 아니라 <b>500</b> 이 난다. {@code ExercisesRepository:19} 의
     * {@code @Cacheable(key = "#id")} 가 <b>키 생성 단계에서</b> {@code IllegalArgumentException:
     * Null key returned for cache operation} 을 던지기 때문이다 — {@code WHERE e.id = :id} 쿼리는
     * 실행조차 되지 않아 "매치 0건 → Optional.empty() → 404" 경로에 도달하지 못한다.
     *
     * <p>🔴 <b>예전에는 온보딩을 마친 정상 사용자만 맞았다.</b> {@code startAnalysis} 가 {@code preferredUrl} 을 먼저 검사해서
     * 온보딩 안 한 회원은 다른 이유로 400 을 받고 끝났다 — 정상적으로 쓰는 사용자일수록 5xx 를 받는 구조였다. 그 검사는 #802 로
     * 없어졌으므로 이제는 이 필드가 없으면 누구나 같은 5xx 를 받는다(위 {@code @NotNull} 이 400 으로 막는다).
     */
    @NotNull(message = "운동 ID는 필수입니다.")
    @Schema(description = "운동 ID",
            requiredMode = Schema.RequiredMode.REQUIRED)
    private Long exerciseId;

    /**
     * 스쿼트 깊이 모드(2026-09-21). 스쿼트가 아니거나 생략하면 FULL로 취급한다.
     * 종목 선택과 같은 화면에서 고르므로 별도 검증은 없다.
     */
    @Schema(description = "스쿼트 깊이 모드 (FULL/HALF, 생략 시 FULL)")
    private SquatDepthMode depthMode;

    /**
     * 세트당 목표 횟수(선택). 생략하면 {@code RecommendationService} 공식(페르소나·레벨)으로 채운다 —
     * 화면이 «추천값 미리 채우기» 를 하려면 {@code GET /recommendations/next-session} 의 {@code targetReps}.
     * 세트 경계는 «rep 이 이 값에 닿는 순간» 이라 세션 도중 바꿀 수 없다(lunge-and-set-backend.md §7).
     */
    @Min(value = 1, message = "세트당 목표 횟수는 1 이상이어야 합니다.")
    @Schema(description = "세트당 목표 횟수. 생략하면 추천 공식(페르소나·레벨)", example = "12")
    private Integer targetRepsPerSet;

    /** 목표 세트 수(선택). 세트 «수» 는 공식이 없어 사용자 값만 쓴다. 생략 = 열린 세트(끝낼 때까지). */
    @Min(value = 1, message = "목표 세트 수는 1 이상이어야 합니다.")
    @Schema(description = "목표 세트 수. 생략하면 열린 세트", example = "3")
    private Integer targetSets;

    /**
     * 입력 방식(선택, 2026-12-17). {@code DEVICE} 면 AI 가 세션 시작 때 검출기 자리를 잡지 않는다 — 좌표 세션은 서버
     * 검출기를 안 쓰는데, 자리부터 잡으면 시작이 몰릴 때 «동시 세션 상한» 으로 거절됐다. 생략하면 {@code SERVER} 와 같다.
     */
    @Schema(description = "입력 방식 (DEVICE = 폰이 관절 좌표를 보냄, SERVER = 사진을 보냄). 생략하면 SERVER", example = "DEVICE")
    private PoseInputSource inputSource;

}
