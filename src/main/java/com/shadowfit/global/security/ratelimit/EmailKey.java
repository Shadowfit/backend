package com.shadowfit.global.security.ratelimit;

import java.util.Locale;

/**
 * 계정 단위 한도가 쓰는 이메일 키 — 앞뒤 공백과 대소문자만 무시한다.
 *
 * <p>DB 콜레이션({@code utf8mb4_unicode_ci})은 이보다 넓어 <b>악센트까지</b> 무시한다. 그래서 {@code kím@x.com} 으로 찾아도
 * {@code kim@x.com} 회원이 나온다. 한도는 두 주소를 따로 세므로, 찾은 회원을 그대로 쓰면 글자를 바꿔 가며 한 계정의 비밀번호·재설정
 * 코드를 한도 없이 찍을 수 있었다(2026-12-25). 이메일로 회원을 찾은 뒤에는 {@link #same} 으로 «한도가 센 그 계정» 인지 확인한다.
 */
public final class EmailKey {

    private EmailKey() {
    }

    public static String of(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    /** 한도가 같은 계정으로 세는 두 주소인가. {@code equalsIgnoreCase} 는 터키어 ı 처럼 한도 키와 다르게 접는 글자가 있어 안 쓴다. */
    public static boolean same(String typed, String stored) {
        return of(typed).equals(of(stored));
    }
}
