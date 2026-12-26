package com.shadowfit.repository.moderation;

import com.shadowfit.model.moderation.ContentReport;
import com.shadowfit.model.moderation.ReportReason;
import com.shadowfit.model.moderation.ReportStatus;
import com.shadowfit.model.moderation.ReportTargetType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

public interface ContentReportRepository extends JpaRepository<ContentReport, Long> {

    boolean existsByReporterIdAndTargetTypeAndTargetId(Long reporterId, ReportTargetType targetType, Long targetId);

    boolean existsByTargetTypeAndTargetId(ReportTargetType targetType, Long targetId);

    /** 자동 숨김 판정 — 이 대상을 신고한 «서로 다른» 사람 수(검토 전 신고만). UNIQUE 라 사실상 행 수와 같다. */
    @Query("select count(distinct r.reporter.id) from ContentReport r "
            + "where r.targetType = :type and r.targetId = :targetId "
            + "and r.status = com.shadowfit.model.moderation.ReportStatus.OPEN")
    long countOpenReporters(@Param("type") ReportTargetType type, @Param("targetId") Long targetId);

    /** 내가 신고한 대상 id(처리 상태와 무관) — 신고한 사람에게는 1건부터 안 보인다(문서 40 R2). */
    @Query("select r.targetId from ContentReport r where r.reporter.id = :reporterId and r.targetType = :type")
    List<Long> findTargetIdsByReporter(@Param("reporterId") Long reporterId, @Param("type") ReportTargetType type);

    /** 관리자 처리 — 그 대상의 검토 전 신고를 한꺼번에 닫는다. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update ContentReport r set r.status = :status, r.resolvedAt = :now, r.resolvedBy = :by "
            + "where r.targetType = :type and r.targetId = :targetId "
            + "and r.status = com.shadowfit.model.moderation.ReportStatus.OPEN")
    int resolveOpen(@Param("type") ReportTargetType type, @Param("targetId") Long targetId,
                    @Param("status") ReportStatus status, @Param("now") LocalDateTime now, @Param("by") String by);

    /** 관리자 목록의 사유 분포 — 한 페이지의 대상들에 대해 (id, 사유, 건수). */
    @Query("select r.targetId as targetId, r.reason as reason, count(r) as count from ContentReport r "
            + "where r.targetType = :type and r.targetId in :ids and r.status = :status "
            + "group by r.targetId, r.reason")
    List<ReasonCount> countReasons(@Param("type") ReportTargetType type, @Param("ids") Collection<Long> ids,
                                   @Param("status") ReportStatus status);

    /** 신고 당시 응원 문구 — 한 페이지의 응원들에 대해, 오래된 신고부터. */
    @Query("select r.targetId as targetId, r.reportedText as text from ContentReport r "
            + "where r.targetType = com.shadowfit.model.moderation.ReportTargetType.CHEER "
            + "and r.targetId in :ids and r.status = :status and r.reportedText is not null order by r.id")
    List<ReportedText> findReportedTexts(@Param("ids") Collection<Long> ids, @Param("status") ReportStatus status);

    interface ReportedText {
        Long getTargetId();
        String getText();
    }

    interface ReasonCount {
        Long getTargetId();
        ReportReason getReason();
        Long getCount();
    }
}
