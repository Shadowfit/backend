package com.shadowfit.service.member;

import com.shadowfit.global.config.AsyncConfig;
import com.shadowfit.global.security.ratelimit.EmailKey;
import com.shadowfit.model.member.PasswordResetCode;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.repository.member.PasswordResetCodeRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Async;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDateTime;

/**
 * 재설정 코드를 만들어 메일로 보낸다(문서 41). 발송 업체를 고르지 않는다 — SMTP 접속 정보({@code MAIL_*})만 받는다.
 *
 * <p>회원 조회부터 통째로 {@code @Async} 다. 응답을 기다리는 쪽에서 하면 가입한 주소만 BCrypt·메일 접속만큼 늦어져
 * 응답 시간으로 가입 여부가 드러난다.
 */
@Slf4j
@Component
public class PasswordResetMailer {

    /** Claude 선택(사용자 미확정): 메일을 열어 옮겨 적기에 넉넉하고, 남의 화면에 오래 남지 않을 만큼. */
    static final int VALID_MINUTES = 10;

    private final MemberRepository memberRepository;
    private final PasswordResetCodeRepository codeRepository;
    private final PasswordEncoder passwordEncoder;
    private final ObjectProvider<JavaMailSender> mailSender;
    private final Clock clock;
    private final String from;
    private final boolean enabled;
    private final SecureRandom random = new SecureRandom();

    public PasswordResetMailer(MemberRepository memberRepository, PasswordResetCodeRepository codeRepository,
                               PasswordEncoder passwordEncoder, ObjectProvider<JavaMailSender> mailSender, Clock clock,
                               @Value("${spring.mail.host:}") String host,
                               @Value("${password-reset.mail-from:}") String from) {
        this.memberRepository = memberRepository;
        this.codeRepository = codeRepository;
        this.passwordEncoder = passwordEncoder;
        this.mailSender = mailSender;
        this.clock = clock;
        this.from = from;
        this.enabled = StringUtils.hasText(host) && StringUtils.hasText(from);
        if (!enabled) {
            log.info("비밀번호 재설정 메일 꺼짐 — MAIL_HOST·MAIL_FROM 이 비어 있다. 요청은 503(A011) 으로 답한다.");
        }
    }

    /** 메일을 보낼 수 있게 설정됐나. */
    public boolean isEnabled() {
        return enabled;
    }

    @Async(AsyncConfig.MAIL_EXECUTOR)
    public void issue(String email) {
        try {
            memberRepository.findByEmail(email)
                    .filter(member -> EmailKey.same(email, member.getEmail())) // 한도가 센 그 계정일 때만
                    // 관리자는 메일로 바꿀 수 없다. Claude 선택(사용자 미확정): 메일함 하나가 뚫리면 관리자 웹까지 열리는 것을 막는다.
                    .filter(member -> member.getRole() != UserRole.ADMIN)
                    .ifPresent(member -> {
                        String code = String.format("%06d", random.nextInt(1_000_000));
                        codeRepository.save(new PasswordResetCode(member.getId(), passwordEncoder.encode(code),
                                LocalDateTime.now(clock).plusMinutes(VALID_MINUTES), 0));
                        // 입력값이 아니라 가입된 주소로 보낸다.
                        send(member.getEmail(), code);
                    });
        } catch (RuntimeException e) {
            // 사용자는 «다시 받기» 로 이어 간다. 메일 예외의 메시지에는 받는 주소가 들어가므로 종류만 남긴다.
            log.error("비밀번호 재설정 메일 발송 실패: {}", e.getClass().getSimpleName());
        }
    }

    private void send(String to, String code) {
        SimpleMailMessage mail = new SimpleMailMessage();
        mail.setFrom(from);
        mail.setTo(to);
        mail.setSubject("[Shadowpose] 비밀번호 재설정 코드");
        mail.setText("""
                비밀번호 재설정 코드: %s

                앱에 이 숫자 6자리를 입력해 주세요. %d분 동안 쓸 수 있어요.

                요청한 적이 없다면 이 메일을 무시하세요. 비밀번호는 바뀌지 않아요.
                코드를 다른 사람에게 알려 주지 마세요. Shadowpose는 코드를 묻지 않아요.
                """.formatted(code, VALID_MINUTES));
        mailSender.getObject().send(mail);
    }
}
