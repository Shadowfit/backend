package com.shadowfit.model.group;

import com.shadowfit.model.member.Member;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;

/**
 * 피드 글 아래 «내 응원 한마디»(V27). 한 글에 회원당 한 줄 — 다시 보내면 {@link #changeMessage} 로 바뀐다.
 *
 * <p>{@code @DynamicUpdate} — 바뀐 컬럼만 쓴다. 전체를 쓰면 작성자가 문구를 고치는 사이 걸린 자동 숨김({@code moderation_status})을
 * 읽어 둔 옛 값(null)으로 되돌린다(2026-12-25).
 */
@Entity
@DynamicUpdate
@Table(name = "event_cheers",
        uniqueConstraints = @UniqueConstraint(columnNames = {"event_id", "member_id"}))
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@ToString(exclude = {"event", "member"})
public class EventCheer {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "event_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private GroupEvent event;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "member_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private Member member;

    @Column(nullable = false, length = 100)
    private String message;

    @CreationTimestamp
    @Column(name = "created_at", updatable = false, nullable = false)
    private LocalDateTime createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    /**
     * 검수 상태(V42, 문서 40 R2·R4). {@code null} 정상, HIDDEN 누적 신고로 자동 숨김, REMOVED 관리자 삭제.
     * 둘 다 피드에서 빠진다. 행은 지우지 않는다 — 관리자가 복구할 수 있다.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "moderation_status", length = 20)
    private com.shadowfit.model.moderation.ModerationStatus moderationStatus;

    /**
     * 신고됐거나 숨김·삭제된 응원을 작성자가 지웠다(V53). 행을 지우면 다시 쓸 때 숨김이 풀리고 신고도 끊겨서 표시만 한다.
     * 누구에게도 안 보이고, 관리자가 복구해도 그대로다. 다시 쓰면 풀린다. 신고가 없는 응원은 행을 지운다.
     */
    @Column(nullable = false)
    private boolean withdrawn;

    /** 관리자 조치 — 삭제(REMOVED)·복구(null). 자동 숨김은 경합 때문에 조건부 UPDATE 로 한다(저장소). */
    public void moderate(com.shadowfit.model.moderation.ModerationStatus status) {
        this.moderationStatus = status;
    }

    public void withdraw() {
        this.withdrawn = true;
        this.message = ""; // 신고 당시 문구는 content_reports.reported_text 에 있다
    }

    public void changeMessage(String message) {
        this.message = message;
        this.withdrawn = false;
    }
}
