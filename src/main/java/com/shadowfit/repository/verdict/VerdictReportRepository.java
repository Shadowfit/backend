package com.shadowfit.repository.verdict;

import com.shadowfit.model.verdict.VerdictReason;
import com.shadowfit.model.verdict.VerdictReport;
import com.shadowfit.model.verdict.VerdictTruth;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface VerdictReportRepository extends JpaRepository<VerdictReport, Long> {

    List<VerdictReport> findBySessionIdOrderByIdAsc(Long sessionId);

    Optional<VerdictReport> findBySessionIdAndRepCountedAndRepNo(Long sessionId, boolean repCounted, int repNo);

    /** 회원이 이유를 바꾼다. 관리자가 확인한 뒤면 0. */
    @Modifying
    @Query("update VerdictReport v set v.reason = :reason where v.id = :id and v.truth is null")
    int changeReason(@Param("id") Long id, @Param("reason") VerdictReason reason);

    @Modifying
    @Query("update VerdictReport v set v.truth = :truth, v.reviewedAt = :now, v.reviewedBy = :admin where v.id = :id")
    int review(@Param("id") Long id, @Param("truth") VerdictTruth truth, @Param("admin") String admin, @Param("now") LocalDateTime now);

    /** 관리자 — 확인 전. 오래 기다린 것부터. */
    @EntityGraph(attributePaths = {"session", "session.exercise"})
    Page<VerdictReport> findByTruthIsNullOrderByIdAsc(Pageable pageable);

    /** 관리자 — 확인함. 최근에 확인한 것부터. */
    @EntityGraph(attributePaths = {"session", "session.exercise"})
    Page<VerdictReport> findByTruthIsNotNullOrderByReviewedAtDescIdDesc(Pageable pageable);

    /** 라벨로 내보낼 것 — 정답이 정해진 것만. */
    @EntityGraph(attributePaths = {"session", "session.exercise"})
    List<VerdictReport> findByTruthInOrderByIdAsc(List<VerdictTruth> truths);
}
