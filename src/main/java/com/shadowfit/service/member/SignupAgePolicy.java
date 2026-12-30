package com.shadowfit.service.member;

import java.time.LocalDate;
import java.time.Period;

/**
 * 만 14세 이상만 가입할 수 있다(#1514, 2026-12-30 사용자 결정: 생년월일을 받아 확인하고 저장하지 않는다).
 *
 * <p>생일 당일부터 만 나이가 오른다. 2월 29일생은 평년에 3월 1일부터로 본다({@link Period} 의 계산, 하루 늦은 쪽) — 법의 해석은 확인하지 않았다.
 * 스스로 적는 값이라 거짓 입력은 막지 못한다. 거절한 사람을 기억하지도 않는다 — 기억하려면 아동일 수 있는 사람의 정보를 저장해야 한다.
 */
final class SignupAgePolicy {

    static final int MIN_AGE = 14;

    private SignupAgePolicy() {
    }

    static boolean isAllowed(LocalDate birthDate, LocalDate today) {
        return Period.between(birthDate, today).getYears() >= MIN_AGE;
    }
}
