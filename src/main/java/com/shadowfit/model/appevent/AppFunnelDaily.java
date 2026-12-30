package com.shadowfit.model.appevent;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDate;

/** 단계별 하루 개수(V64). 회원 번호가 없어 원본({@link AppEvent})을 지운 뒤에도 남긴다. */
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "app_funnel_daily", uniqueConstraints = @UniqueConstraint(columnNames = {"counted_on", "stage"}))
public class AppFunnelDaily {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "counted_on", nullable = false)
    private LocalDate countedOn;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 30)
    private AppFunnelStage stage;

    @Column(nullable = false)
    private int attempts;

    public AppFunnelDaily(LocalDate countedOn, AppFunnelStage stage, int attempts) {
        this.countedOn = countedOn;
        this.stage = stage;
        this.attempts = attempts;
    }
}
