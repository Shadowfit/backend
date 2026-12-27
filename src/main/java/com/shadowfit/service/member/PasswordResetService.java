package com.shadowfit.service.member;

import com.shadowfit.dto.login.PasswordResetConfirmDto;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.global.security.ratelimit.EmailKey;
import com.shadowfit.global.security.ratelimit.LoginAttemptLimiter;
import com.shadowfit.global.security.ratelimit.PasswordResetLimiter;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.PasswordResetCode;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.repository.member.PasswordResetCodeRepository;
import com.shadowfit.repository.member.RefreshTokenRepository;
import com.shadowfit.repository.notification.PushTokenRepository;
import com.shadowfit.service.socket.GroupSocketRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

/**
 * 비밀번호 재설정(문서 41) — 메일로 받은 코드로 본인을 확인하고 새 비밀번호로 바꾼다.
 *
 * <p>어느 응답도 가입 여부를 알려 주지 않는다: 요청은 늘 같은 답이고, 확인의 실패는 «없는 계정·틀린 코드·지난 코드·횟수 초과» 가
 * 모두 같은 코드(A010)다.
 */
@Service
@RequiredArgsConstructor
public class PasswordResetService {

    /** Claude 선택(사용자 미확정): 코드 하나에 5번 — 잘못 옮겨 적는 것은 받아 주고 찍는 것은 막는다. 넘으면 새로 받아야 한다. */
    static final int MAX_ATTEMPTS = 5;

    private final PasswordResetMailer mailer;
    private final PasswordResetLimiter resetLimiter;
    private final LoginAttemptLimiter loginAttemptLimiter;
    private final MemberRepository memberRepository;
    private final PasswordResetCodeRepository codeRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PushTokenRepository pushTokenRepository;
    private final GroupSocketRegistry groupSocketRegistry;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;

    public void request(String email) {
        // 메일 설정 여부는 계정과 무관하므로 말해도 된다. 조용히 성공으로 답하면 사용자가 안 올 메일을 기다린다.
        if (!mailer.isEnabled()) {
            throw new BusinessException(ErrorCode.PASSWORD_RESET_UNAVAILABLE);
        }
        resetLimiter.acquireOrThrow(email);
        mailer.issue(email);
    }

    /** 실패해도 커밋한다 — 롤백하면 방금 쓴 시도 횟수가 되돌아가 무제한으로 찍을 수 있다. 던지기 전에 바꾸는 것은 그 횟수뿐이다. */
    @Transactional(noRollbackFor = BusinessException.class)
    public void confirm(PasswordResetConfirmDto dto) {
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS); // DATETIME·JWT iat 과 같은 초 단위
        Member member = memberRepository.findByEmail(dto.email())
                .filter(m -> EmailKey.same(dto.email(), m.getEmail())) // 한도가 센 그 계정일 때만
                .orElse(null);
        if (member == null || codeRepository.tryAttempt(member.getId(), MAX_ATTEMPTS, now) == 0) {
            passwordEncoder.encode(dto.code()); // 대조와 같은 시간을 쓴다 — 응답 시간으로 가입 여부가 새지 않게
            throw new BusinessException(ErrorCode.PASSWORD_RESET_CODE_INVALID);
        }
        Long memberId = member.getId();
        String hash = codeRepository.findById(memberId).map(PasswordResetCode::getCodeHash).orElse("");
        if (!passwordEncoder.matches(dto.code(), hash)) {
            throw new BusinessException(ErrorCode.PASSWORD_RESET_CODE_INVALID);
        }

        memberRepository.updatePassword(memberId, passwordEncoder.encode(dto.newPassword()), now);
        codeRepository.deleteByMemberId(memberId);
        // 남이 쓰고 있었을 수 있으니 전부 끊는다 — 재발급·푸시·소켓, 그리고 남은 access 는 credentialsChangedAt 이 막는다.
        refreshTokenRepository.deleteByMemberId(memberId);
        pushTokenRepository.deleteByMemberId(memberId);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                groupSocketRegistry.disconnectMember(memberId);
                loginAttemptLimiter.recordSuccess(dto.email()); // 옛 비밀번호로 틀린 횟수 때문에 바로 못 들어가는 일이 없게
            }
        });
    }
}
