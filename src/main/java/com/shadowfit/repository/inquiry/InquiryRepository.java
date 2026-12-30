package com.shadowfit.repository.inquiry;

import com.shadowfit.model.inquiry.Inquiry;
import com.shadowfit.model.inquiry.InquiryCause;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface InquiryRepository extends JpaRepository<Inquiry, Long> {

    List<Inquiry> findTop100ByMemberIdOrderByIdDesc(Long memberId);

    long countByMemberIdAndAnsweredAtIsNull(Long memberId);

    long countByMemberIdAndCreatedAtGreaterThanEqual(Long memberId, LocalDateTime since);

    long countByMemberIdAndAnsweredAtIsNotNullAndAnswerReadAtIsNull(Long memberId);

    /**
     * 본인 것만, 화면에서 본 그 답변까지만 읽음으로 바꾼다. 그 사이 관리자가 답을 고쳤으면 {@code answeredAt} 이 더 늦어
     * 그대로 «안 읽음» 으로 남는다.
     */
    @Modifying
    @Query("update Inquiry i set i.answerReadAt = :now where i.member.id = :memberId "
            + "and i.answeredAt <= :seenUntil and i.answerReadAt is null")
    int markRead(@Param("memberId") Long memberId, @Param("seenUntil") LocalDateTime seenUntil, @Param("now") LocalDateTime now);

    /** 원인별 집계용(#1472). 내용과 회원은 읽지 않는다. */
    @Query("select i.cause as cause, i.issueNumber as issueNumber, i.createdAt as createdAt, "
            + "i.firstAnsweredAt as firstAnsweredAt, i.resolvedAt as resolvedAt "
            + "from Inquiry i where i.createdAt >= :from and i.createdAt < :to")
    List<Handling> findHandling(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    interface Handling {
        InquiryCause getCause();
        Integer getIssueNumber();
        LocalDateTime getCreatedAt();
        LocalDateTime getFirstAnsweredAt();
        LocalDateTime getResolvedAt();
    }

    /** 관리자 — 답변 대기. 오래 기다린 것부터. */
    @EntityGraph(attributePaths = "member")
    Page<Inquiry> findByAnsweredAtIsNullOrderByIdAsc(Pageable pageable);

    /** 관리자 — 답변한 것. 최근에 답한 것부터. */
    @EntityGraph(attributePaths = "member")
    Page<Inquiry> findByAnsweredAtIsNotNullOrderByAnsweredAtDescIdDesc(Pageable pageable);
}
