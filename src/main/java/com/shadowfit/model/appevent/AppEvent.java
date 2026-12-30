package com.shadowfit.model.appevent;

import com.shadowfit.model.member.Member;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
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
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;

/** 앱에서 온 이벤트 한 줄(V64, #1452). 선택 동의한 회원의 것만 있고, 저장한 뒤 고치지 않는다. */
@Entity
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Table(name = "app_events", uniqueConstraints = @UniqueConstraint(columnNames = {"member_id", "event_id"}))
public class AppEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "member_id", nullable = false, updatable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private Member member;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "event_id", nullable = false, length = 36, updatable = false)
    private String eventId;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "attempt_id", nullable = false, length = 36, updatable = false)
    private String attemptId;

    @Column(nullable = false, length = 40, updatable = false)
    private String name;

    @Column(length = 20, updatable = false)
    private String choice;

    @Column(length = 20, updatable = false)
    private String detail;

    /** 종목 번호({@code exercise_opened}·{@code start_pressed})나 세션 번호({@code session_started}). */
    @Column(name = "ref_id", updatable = false)
    private Long refId;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private LocalDateTime occurredAt;

    @Column(name = "received_at", nullable = false, updatable = false)
    private LocalDateTime receivedAt;

    @Column(name = "app_version", length = 20, updatable = false)
    private String appVersion;
}
