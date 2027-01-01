package com.shadowfit.model.audit;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 저장된 합계값을 다시 계산해 바꾼 기록 한 줄(V69, #1410). 바꾼 것과 같은 트랜잭션에 남기고 고치지 않는다. */
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "derived_value_changes")
public class DerivedValueChange {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "changed_at", nullable = false)
    private LocalDateTime changedAt;

    @Column(name = "changed_by", nullable = false, length = 100)
    private String changedBy;

    @Column(name = "member_id", nullable = false)
    private Long memberId;

    @Column(name = "session_id")
    private Long sessionId;

    @Column(name = "log_date")
    private LocalDate logDate;

    @Column(nullable = false, length = 40)
    private String field;

    @Column(name = "before_value", length = 100)
    private String beforeValue;

    @Column(name = "after_value", length = 100)
    private String afterValue;

    public DerivedValueChange(LocalDateTime changedAt, String changedBy, Long memberId, Long sessionId, LocalDate logDate,
                              String field, String beforeValue, String afterValue) {
        this.changedAt = changedAt;
        this.changedBy = changedBy;
        this.memberId = memberId;
        this.sessionId = sessionId;
        this.logDate = logDate;
        this.field = field;
        this.beforeValue = beforeValue;
        this.afterValue = afterValue;
    }
}
