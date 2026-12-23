package com.shadowfit.repository.report;

import com.shadowfit.model.report.ReportPose;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface ReportPoseRepository extends JpaRepository<ReportPose, Long> {

    // 좌표 문자열만 꺼낸다 — 엔티티로 읽으면 쓰지도 않을 Report 연관까지 프록시로 딸려 온다.
    @Query("SELECT p.jointCoordinates FROM ReportPose p WHERE p.reportId = :reportId")
    Optional<String> findJointCoordinatesByReportId(@Param("reportId") Long reportId);
}
