package com.shadowfit.repository.moderation;

import com.shadowfit.model.moderation.ModerationAction;
import com.shadowfit.model.moderation.ReportTargetType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ModerationActionRepository extends JpaRepository<ModerationAction, Long> {

    /** 감사 로그 — 최근 것부터. 대상 종류·id 로 좁힐 수 있다(둘 다 null 이면 전부). */
    @Query("select a from ModerationAction a "
            + "where (:type is null or a.targetType = :type) and (:targetId is null or a.targetId = :targetId) "
            + "order by a.id desc")
    Page<ModerationAction> search(@Param("type") ReportTargetType type, @Param("targetId") Long targetId, Pageable pageable);
}
