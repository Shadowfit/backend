package com.shadowfit.model.inquiry;

import com.shadowfit.model.member.Member;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

import java.time.LocalDateTime;

/** 1:1 문의 한 건과 그 답변(V48, 문서 42). 본인과 관리자만 본다. */
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "inquiries")
public class Inquiry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "member_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private Member member;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private InquiryCategory category;

    @Column(nullable = false, length = 1000)
    private String content;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    /** null 이면 답변 대기. */
    @Column(length = 1000)
    private String answer;

    @Column(name = "answered_at")
    private LocalDateTime answeredAt;

    /** 답한 관리자의 이메일. 회원에게는 내보내지 않는다. */
    @Column(name = "answered_by", length = 100)
    private String answeredBy;

    @Column(name = "answer_read_at")
    private LocalDateTime answerReadAt;

    /** 회원이 함께 보낸 기기 정보. null 이면 붙이지 않았다. */
    @Embedded
    private InquiryDiagnostics diagnostics;

    public Inquiry(Member member, InquiryCategory category, String content, InquiryDiagnostics diagnostics, LocalDateTime now) {
        this.member = member;
        this.category = category;
        this.content = content;
        this.diagnostics = diagnostics;
        this.createdAt = now;
    }

    /** 다시 답하면 덮어쓴다. 고친 답도 새 답이라 «안 읽음» 으로 돌린다. */
    public void answer(String answer, String adminEmail, LocalDateTime now) {
        this.answer = answer;
        this.answeredBy = adminEmail;
        this.answeredAt = now;
        this.answerReadAt = null;
    }
}
