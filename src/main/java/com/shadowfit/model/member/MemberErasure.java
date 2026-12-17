package com.shadowfit.model.member;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 파기 기록 한 건 — 이 회원을 지웠다(V44). 개인정보 없이 id 와 가입 시각만 둔다.
 *
 * <p>백업에서 복원하면 덤프 뒤에 탈퇴한 회원이 되살아난다. 이 기록은 S3 로도 내보내져 복원 뒤 다시 부어지고,
 * {@code ErasureReplayService} 가 되살아난 회원을 다시 지운다 ({@code docs/decisions/erasure-survives-restore.md}).
 * 쓰기는 {@code MemberErasureRepository#record} 의 SQL 로만 한다 — 가입 시각을 DB 값 그대로 옮기려고.
 */
@Entity
@Table(name = "member_erasures")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class MemberErasure {

    @Id
    @Column(name = "member_id")
    private Long memberId;

    @Column(name = "member_created_at")
    private LocalDateTime memberCreatedAt;

    @Column(name = "erased_at", nullable = false)
    private LocalDateTime erasedAt;
}
