package com.shadowfit.model.admin;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** 관리자가 판정 설정을 바꾼 기록 한 줄(V63, #1474). 지우지 않고, 나중에 고칠 수 있는 것은 이유뿐이다. */
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "admin_changes")
public class AdminChange {

    private static final int SUMMARY_MAX = 300;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "changed_at", nullable = false, updatable = false)
    private LocalDateTime changedAt;

    @Column(name = "changed_by", length = 100, updatable = false)
    private String changedBy;

    @Column(name = "exercise_id", nullable = false, updatable = false)
    private Long exerciseId;

    @Column(nullable = false, length = SUMMARY_MAX, updatable = false)
    private String summary;

    @Column(length = 300)
    private String reason;

    public AdminChange(LocalDateTime changedAt, String changedBy, Long exerciseId, String summary) {
        this.changedAt = changedAt;
        this.changedBy = changedBy;
        this.exerciseId = exerciseId;
        this.summary = summary.length() > SUMMARY_MAX ? summary.substring(0, SUMMARY_MAX) : summary;
    }

    public void writeReason(String reason) {
        this.reason = reason;
    }
}
