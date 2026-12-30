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

    /** 관리자가 고른 원인(#1472). null 이면 아직 안 골랐다. */
    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    private InquiryCause cause;

    /** 이어진 GitHub 이슈 번호. 이슈에는 회원 정보를 옮기지 않는다. */
    @Column(name = "issue_number")
    private Integer issueNumber;

    /** 처음 답한 시각. {@code answeredAt} 은 답을 고칠 때마다 바뀐다. */
    @Column(name = "first_answered_at")
    private LocalDateTime firstAnsweredAt;

    @Column(name = "resolved_at")
    private LocalDateTime resolvedAt;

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
        if (this.answeredAt == null) {
            this.firstAnsweredAt = now;
        }
        this.answer = answer;
        this.answeredBy = adminEmail;
        this.answeredAt = now;
        this.answerReadAt = null;
    }

    /** 원인과 처리 상태. 회원에게 보이는 답변은 건드리지 않는다. 이미 해결된 문의를 다시 저장해도 처음 해결한 시각이 남는다. */
    public void triage(InquiryCause cause, Integer issueNumber, boolean resolved, LocalDateTime now) {
        this.cause = cause;
        this.issueNumber = issueNumber;
        this.resolvedAt = !resolved ? null : resolvedAt != null ? resolvedAt : now;
    }
}
