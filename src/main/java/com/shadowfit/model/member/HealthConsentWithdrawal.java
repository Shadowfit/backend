package com.shadowfit.model.member;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 건강정보 동의를 거둔 상태인 회원(V59, #1512). 다시 동의하면 행을 지운다. 언제 동의하고 거뒀는지의 이력은 {@link MemberConsent} 에 있다.
 */
@Entity
@Table(name = "health_consent_withdrawals")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
public class HealthConsentWithdrawal {

    @Id
    @Column(name = "member_id")
    private Long memberId;

    @Column(name = "withdrawn_at", nullable = false)
    private LocalDateTime withdrawnAt;
}
