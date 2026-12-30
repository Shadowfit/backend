package com.shadowfit.global.error;

import com.shadowfit.model.member.Member;
import lombok.Getter;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 정지된 계정(문서 40 R4). {@link BusinessException} 과 다른 점은 «언제까지» 와 계정 삭제를 요청할 곳을 문구에 싣는다는 것이다.
 * 정지 중에는 로그인이 안 돼 스스로 탈퇴할 수 없으므로 메일 요청이 유일한 길이다.
 */
@Getter
public class AccountSuspendedException extends BusinessException {

    private static final DateTimeFormatter UNTIL = DateTimeFormatter.ofPattern("yyyy년 M월 d일 HH:mm");

    private final String userMessage;

    public AccountSuspendedException(LocalDateTime until, String supportEmail) {
        super(ErrorCode.ACCOUNT_SUSPENDED);
        this.userMessage = messageFor(until, supportEmail);
    }

    /** @param supportEmail 비어 있으면 삭제 안내를 붙이지 않는다 — 계정 삭제 페이지의 «메일로 요청» 절과 같은 규칙. */
    public static String messageFor(LocalDateTime until, String supportEmail) {
        String message = until.isBefore(Member.SUSPENDED_FOREVER)
                ? "이용이 정지된 계정입니다. " + until.format(UNTIL) + "까지 이용할 수 없습니다."
                : "이용이 영구 정지된 계정입니다.";
        if (supportEmail == null || supportEmail.isBlank()) {
            return message;
        }
        return message + " 계정 삭제를 원하면 가입한 이메일에서 " + supportEmail.strip() + " 로 «계정 삭제 요청» 메일을 보내 주세요.";
    }
}
