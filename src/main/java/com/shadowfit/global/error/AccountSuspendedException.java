package com.shadowfit.global.error;

import com.shadowfit.model.member.Member;
import lombok.Getter;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/** 정지된 계정(문서 40 R4). {@link BusinessException} 과 다른 점은 «언제까지» 를 문구에 싣는다는 것뿐이다. */
@Getter
public class AccountSuspendedException extends BusinessException {

    private static final DateTimeFormatter UNTIL = DateTimeFormatter.ofPattern("yyyy년 M월 d일 HH:mm");

    private final String userMessage;

    public AccountSuspendedException(LocalDateTime until) {
        super(ErrorCode.ACCOUNT_SUSPENDED);
        this.userMessage = messageFor(until);
    }

    public static String messageFor(LocalDateTime until) {
        return until.isBefore(Member.SUSPENDED_FOREVER)
                ? "이용이 정지된 계정입니다. " + until.format(UNTIL) + "까지 이용할 수 없습니다."
                : "이용이 영구 정지된 계정입니다.";
    }
}
