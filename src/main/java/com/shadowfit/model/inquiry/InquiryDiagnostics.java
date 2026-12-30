package com.shadowfit.model.inquiry;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * 문의에 붙는 기기 정보(V59, #1507) — 요청·저장·관리자 응답이 같은 모양이라 하나로 쓴다. 회원이 보내기 전에 보고 뺄 수 있다.
 * 자유 글을 받는 칸을 늘리지 않는다: 관절 좌표, 키·몸무게, 다른 회원의 정보가 들어올 자리를 만들지 않기 위해서다.
 * record 가 아닌 이유: QueryDSL 5.1 의 주석 처리기가 @Embeddable record 에서 멈춘다.
 */
@Embeddable
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class InquiryDiagnostics {

    @Schema(nullable = true, example = "1.0.0") @Size(max = 20)
    @Column(name = "diag_app_version", length = 20)
    private String appVersion;

    @Schema(nullable = true, example = "Android 14") @Size(max = 40)
    @Column(name = "diag_os", length = 40)
    private String os;

    @Schema(nullable = true, example = "SM-S918N") @Size(max = 60)
    @Column(name = "diag_device", length = 60)
    private String device;

    @Schema(nullable = true, description = "이 기기에 고른 관절 모델") @Pattern(regexp = "full|lite|unsupported")
    @Column(name = "diag_pose_model", length = 20)
    private String poseModel;

    @Schema(nullable = true, description = "모델을 고를 때 잰 초당 처리 장수") @DecimalMin("0") @DecimalMax("999") @Digits(integer = 3, fraction = 1)
    @Column(name = "diag_fps", precision = 5, scale = 1)
    private BigDecimal fps;

    @Schema(nullable = true) @Pattern(regexp = "wifi|cellular|none|other")
    @Column(name = "diag_network", length = 20)
    private String network;

    @Schema(nullable = true, description = "마지막 서버 오류의 문의 번호") @Pattern(regexp = "[A-Za-z0-9-]{1,64}")
    @Column(name = "diag_error_id", length = 64)
    private String errorId;
}
