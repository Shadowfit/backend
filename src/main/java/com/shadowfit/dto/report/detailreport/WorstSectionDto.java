package com.shadowfit.dto.report.detailreport;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class WorstSectionDto {

    /**
     * 싱크로율이 가장 낮았던 회차 번호 — {@code repTrend} 의 어느 점이 worst 인지 잇는 열쇠다.
     *
     * <p>이게 없으면 클라이언트가 worst 점을 찾는 방법이 두 가지뿐인데 둘 다 취약하다:
     * {@code timeStamp} 문자열 비교(mm:ss 라 같은 초에 걸친 rep 이 둘이면 모호)나
     * {@code reason} 파싱이다. 특히 <b>{@code reason} 문구는 잠정</b>이라(이슈 #80) 거기에
     * 의존하면 문구를 확정하는 순간 프론트가 깨진다.
     *
     * <p>추이({@code repTrend})를 응답에 넣으면서 생긴 필드다. 그전에는 이을 대상이 없어
     * "DTO 구조 유지"로 정해뒀었다(decisions/worst-section-rep-resolution.md §8-3).
     */
    private Integer repNumber;           // 2

    private String exerciseName;         // "스쿼트"
    private String timeStamp;            // "01:15" — 그 회차의 중앙 프레임
    private String reason;               // "2회차 · 싱크로율 75%" (문구 잠정 — 이슈 #80)

    /**
     * 대표 프레임의 {@code pose_data.id} (P5 Tier 0, 32-deferred-items.md). {@code jointCoordinates}
     * 를 여기 바로 담지 않고 PK만 남기는 이유 — 이 DTO는 {@code SessionAnalysisCalculator.calculate}
     * 가 만들어 {@code session_reports.detailed_analysis} 에 그대로 직렬화된다({@code SessionCompletionTx
     * .precomputeReport}). 좌표(약 2.6KB)를 여기 채우면 그 무게가 <b>리포트 행</b>에 실려, 리포트를 읽는
     * 모든 경로(주간 집계의 {@code JSON_TABLE} 포함)가 같이 진다 — 그래서 여기엔 PK 하나만 둔다.
     *
     * <p>좌표 자체는 완료 시점에 {@code session_report_poses} 로 복사된다(V45,
     * decisions/representative-frame-copy-and-raw-retention.md). 이 값은 두 가지에 쓰인다 — 그 복사가
     * 어느 행을 읽을지, 그리고 보존본이 없는 옛 리포트를 원본에서 읽는 폴백의 열쇠.
     * 유효한 대표 프레임이 없으면(§ pickRepresentative) null 일 수 있다.
     */
    private Long poseDataId;

    /**
     * 대표 프레임의 관절 좌표(JSON 문자열, 33관절) — 앱이 그대로 그릴 수 있는 자세 스냅샷.
     *
     * <p>🔴 <b>precompute 시점엔 항상 null 이다.</b> {@code ReportService.buildReportResponse} 가
     * <b>응답 직전에만</b> 채운다 — {@code detailed_analysis} 에는 절대 저장되지 않는다(위
     * {@code poseDataId} 주석 참고). 출처는 보존본({@code session_report_poses})이고, 보존본이 없는 옛
     * 리포트만 원본을 읽는다. 유효한 대표 프레임이 없던 세션이거나, 옛 리포트인데 원본이 이미
     * 지워졌으면(파티션 DROP) null 로 남는다 — 이 경우 프론트는 화면을 그냥 생략한다.
     */
    @Schema(nullable = true)
    private String jointCoordinates;
}
