package com.shadowfit.model.verdict;

import com.shadowfit.model.exercise.Session;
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
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

import java.time.LocalDateTime;

/**
 * 판정 오류 신고 한 건(V55, docs/decisions/verdict-report.md) — 회차 하나에 한 건.
 *
 * <p>고치는 것은 저장소의 UPDATE 로만 한다. 엔티티를 읽어 저장하면 회원이 이유를 바꾸는 사이 관리자가 적은 정답을 덮어쓸 수 있다.
 */
@Entity
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Table(name = "verdict_reports", uniqueConstraints = @UniqueConstraint(
        name = "uk_verdict_reports_rep", columnNames = {"session_id", "rep_counted", "rep_no"}))
public class VerdictReport {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "session_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private Session session;

    /** true 면 {@code repNo} 는 인정 회차, false 면 미인정 시도 번호. */
    @Column(name = "rep_counted", nullable = false)
    private boolean repCounted;

    @Column(name = "rep_no", nullable = false)
    private int repNo;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private VerdictReason reason;

    /** 보낸 순간 AI 가 좋은 자세로 보았는가 — 정석 기준 이상이고 그 회차에 교정 알림이 없다. */
    @Column(name = "ai_good", nullable = false)
    private boolean aiGood;

    @Column(name = "ai_sync_rate", nullable = false, columnDefinition = "DECIMAL(5,2)")
    private double aiSyncRate;

    @Column(name = "ai_knee_angle", columnDefinition = "DECIMAL(5,2)")
    private Double aiKneeAngle;

    /** 그 회차의 교정 알림 종류. 여럿이면 쉼표로 잇는다. */
    @Column(name = "ai_feedback", length = 200)
    private String aiFeedback;

    @Column(name = "ai_reject_reason", length = 32)
    private String aiRejectReason;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    /** null 이면 확인 전. */
    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    private VerdictTruth truth;

    @Column(name = "reviewed_at")
    private LocalDateTime reviewedAt;

    /** 확인한 관리자의 이메일. 회원과 라벨 파일에는 내보내지 않는다. */
    @Column(name = "reviewed_by", length = 100)
    private String reviewedBy;
}
