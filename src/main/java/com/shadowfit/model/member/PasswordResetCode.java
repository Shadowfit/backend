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

/** 메일로 보낸 비밀번호 재설정 코드(V47, 문서 41). 회원당 한 줄 — 다시 요청하면 옛 코드를 덮어쓴다. */
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
@Table(name = "password_reset_codes")
public class PasswordResetCode {

    @Id
    @Column(name = "member_id", nullable = false)
    private Long memberId;

    /** BCrypt — 6자리는 값의 가짓수가 적어 빠른 해시로는 못 지킨다. */
    @Column(name = "code_hash", nullable = false)
    private String codeHash;

    @Column(name = "expires_at", nullable = false)
    private LocalDateTime expiresAt;

    /** 확인을 시도한 횟수. 올리는 길은 {@code PasswordResetCodeRepository.tryAttempt} 하나다. */
    @Column(nullable = false)
    private int attempts;
}
