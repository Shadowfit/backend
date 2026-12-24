package com.shadowfit.model.report;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.MapsId;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

/**
 * 리포트의 대표 프레임 좌표 — 세션 완료 시점에 {@code pose_data} 에서 한 행을 복사해 둔다 (V45,
 * decisions/representative-frame-copy-and-raw-retention.md).
 *
 * <p>리포트가 읽는 좌표는 worst 회차의 대표 프레임 한 장뿐이다. 그걸 원본 표에서 매번 다시 읽으면
 * {@code pose_data} 파티션이 드롭되는 순간 그림이 사라진다 — 이 표는 그 한 장을 원본 TTL 밖에 둔다.
 *
 * <p>{@link Report} 의 컬럼이 아니라 별도 표인 이유 — 이 JSON 은 행 안에 저장되는 크기라
 * (loadtest/results/json-offpage-check-2026-10-02) 리포트 행에 섞으면 리포트를 읽는 모든 경로가
 * 그 무게를 같이 진다. {@code pose_data} 에서 projection 으로 피한 것을 리포트로 옮기지 않는다.
 *
 * <p>PK 는 {@code report_id} 다(리포트당 한 장). 유효한 대표 프레임이 없던 세션은 행이 없다.
 */
@Entity
@Table(name = "session_report_poses")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ReportPose {

    @Id
    @Column(name = "report_id")
    private Long reportId;

    // 좌표는 신체 정보라 리포트보다 오래 남으면 안 된다 — 세션 삭제·회원 탈퇴가 리포트를 지우면 같이 지워진다.
    @MapsId
    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "report_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private Report report;

    // PoseData.jointCoordinates 와 같은 선언 — 원본을 그대로 옮긴 값이다.
    @Column(name = "joint_coordinates", columnDefinition = "json", nullable = false)
    private String jointCoordinates;

    private ReportPose(Report report, String jointCoordinates) {
        this.report = report;
        this.jointCoordinates = jointCoordinates;
    }

    public static ReportPose of(Report report, String jointCoordinates) {
        return new ReportPose(report, jointCoordinates);
    }
}
