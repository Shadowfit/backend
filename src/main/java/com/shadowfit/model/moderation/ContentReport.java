package com.shadowfit.model.moderation;

import com.shadowfit.model.member.Member;
import jakarta.persistence.Column;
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
import jakarta.persistence.UniqueConstraint;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

import java.time.LocalDateTime;

/** 신고 한 건(V42, 문서 40 R1·R2). 같은 사람이 같은 대상을 두 번 신고할 수 없다 — «서로 다른 N명» 판정의 근거. */
@Entity
@Table(name = "content_reports", uniqueConstraints = @UniqueConstraint(
        name = "uk_content_reports_reporter_target", columnNames = {"reporter_id", "target_type", "target_id"}))
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@ToString(exclude = {"reporter", "targetOwner"})
public class ContentReport {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "reporter_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private Member reporter;

    @Enumerated(EnumType.STRING)
    @Column(name = "target_type", nullable = false, length = 20)
    private ReportTargetType targetType;

    /** 대상 종류에 따라 group_events.id / event_cheers.id / users.id. 다형이라 FK 가 없다. */
    @Column(name = "target_id", nullable = false)
    private Long targetId;

    /** 피신고자 — 탈퇴하면 그 사람에 대한 신고도 지워진다. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "target_owner_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private Member targetOwner;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private ReportReason reason;

    @Column(length = 300)
    private String detail;

    /** 신고 당시 응원 문구(V52) — 작성자가 지우거나 고쳐도 관리자가 본다. 응원이 아니면 null. */
    @Column(length = 100)
    private String reportedText;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    @Builder.Default
    private ReportStatus status = ReportStatus.OPEN;

    @CreationTimestamp
    @Column(name = "created_at", updatable = false, nullable = false)
    private LocalDateTime createdAt;

    private LocalDateTime resolvedAt;

    @Column(length = 100)
    private String resolvedBy;
}
