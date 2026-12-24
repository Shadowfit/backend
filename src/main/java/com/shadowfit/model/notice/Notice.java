package com.shadowfit.model.notice;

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

/** 공지 한 건(V49, 문서 43). */
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "notices")
public class Notice {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100)
    private String title;

    @Column(nullable = false, length = 2000)
    private String content;

    @Column(nullable = false)
    private boolean pinned;

    /** null 이면 초안이거나 내린 글 — 회원에게 안 보인다. */
    @Column(name = "published_at")
    private LocalDateTime publishedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    /** 마지막으로 고친 관리자의 이메일. 회원에게는 내보내지 않는다. */
    @Column(name = "updated_by", nullable = false, length = 100)
    private String updatedBy;

    public Notice(String title, String content, boolean pinned, boolean published, String adminEmail, LocalDateTime now) {
        this.createdAt = now;
        update(title, content, pinned, published, adminEmail, now);
    }

    /** 게시 중인 글을 고쳐도 게시 시각은 그대로다 — 오타를 고칠 때마다 «새 공지» 로 다시 뜨지 않게. */
    public void update(String title, String content, boolean pinned, boolean published, String adminEmail, LocalDateTime now) {
        this.title = title;
        this.content = content;
        this.pinned = pinned;
        if (!published) {
            this.publishedAt = null;
        } else if (this.publishedAt == null) {
            this.publishedAt = now;
        }
        this.updatedAt = now;
        this.updatedBy = adminEmail;
    }
}
