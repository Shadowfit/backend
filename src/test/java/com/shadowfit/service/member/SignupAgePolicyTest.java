package com.shadowfit.service.member;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("만 14세 확인(#1514)")
class SignupAgePolicyTest {

    @ParameterizedTest(name = "{0} 생, 오늘 {1} → {2} ({3})")
    @CsvSource({
            "2012-12-31, 2026-12-30, false, 생일 하루 전",
            "2012-12-30, 2026-12-30, true,  생일 당일",
            "2012-12-29, 2026-12-30, true,  생일 다음 날",
            "2012-02-29, 2026-02-28, false, 2월 29일생의 평년 2월 28일",
            "2012-02-29, 2026-03-01, true,  2월 29일생의 평년 3월 1일",
            "2030-01-01, 2026-12-30, false, 미래 날짜",
    })
    void boundary(LocalDate birth, LocalDate today, boolean allowed, String why) {
        assertThat(SignupAgePolicy.isAllowed(birth, today)).as(why).isEqualTo(allowed);
    }
}
