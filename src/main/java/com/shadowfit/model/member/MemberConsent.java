package com.shadowfit.model.member;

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
 * «이 회원이 이 종류의 문서를 이 버전으로 동의했다» 의 기록 (V36). 한 번 쌓이면 지우지 않는다 — 개정되거나 거둔 뒤 다시
 * 동의하면 새 행이 쌓이고, 거두면 {@link #withdraw} 가 시각만 적는다(V59).
 */
@Entity
@Table(name = "member_consents",
        uniqueConstraints = @UniqueConstraint(name = "uk_member_consent",
                columnNames = {"member_id", "consent_type", "version", "active"}))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
@Builder
public class MemberConsent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "member_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private Member member;

    @Enumerated(EnumType.STRING)
    @Column(name = "consent_type", nullable = false, length = 30)
    private ConsentType consentType;

    @Column(nullable = false, length = 20)
    private String version;

    @Column(name = "agreed_at", nullable = false)
    private LocalDateTime agreedAt;

    /** 동의를 거둔 시각. null 이면 거두지 않았다. */
    @Column(name = "withdrawn_at")
    private LocalDateTime withdrawnAt;

    /** 살아 있으면 true, 거뒀으면 <b>false 가 아니라 null</b> — UNIQUE 가 거둔 행 여러 개를 허용하게 하려고. */
    @Builder.Default
    private Boolean active = true;

    public void withdraw(LocalDateTime at) {
        this.withdrawnAt = at;
        this.active = null;
    }
}
