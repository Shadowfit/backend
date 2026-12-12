package com.shadowfit.service.moderation;

import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 문서 40 R5 — 우회 1~2종이 걸리고, 평범한 문장은 통과한다. 실제 목록 파일로 시험한다. */
class ProfanityFilterTest {

    private final ProfanityFilter filter = new ProfanityFilter();

    @ParameterizedTest
    @ValueSource(strings = {
            "씨발",
            "아 씨발 진짜",
            "씨 발",                 // 한 글자씩 띄어 쓰기
            "씨.발", "씨1발", "씨_발", "씨🔥발", // 특수문자·숫자·이모지 끼우기
            "ㅅㅂ", "ㅅ ㅂ",          // 초성
            "ㅅㅣㅂㅏㄹ",             // 낱자로 풀어 쓰기
            "ㅆㅣ ㅂㅏㄹ",
            "병1신아",
            "FUCK", "f u c k", "ｆｕｃｋ", "fucking",
            "개새끼들",
    })
    void blocksBannedWordsAndCommonBypasses(String text) {
        assertThat(filter.contains(text)).as(text).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "오늘 스쿼트 30개 완료!",
            "다시 발목이 아파서 쉬었어요",   // 공백을 다 지우면 «시발» 이 된다
            "그 시 발표회 갔다 왔어",
            "운동의 시발점은 습관이다",       // 허용 낱말
            "보지 마세요 ㅋㅋ",               // «보지» 는 목록에 없다
            "남자지만 요가 좋아해요",
            "5개년 계획 세웠다",
            "불이 꺼져서 일찍 잤어",
            "서랍을 뒤져라",
            "새끼 고양이랑 산책",
            "shiitake mushroom",
            "fire retardant",
            "투병 신경 쓰지 마",
            "jiho92",
            "🔥🔥🔥",
    })
    void letsOrdinarySentencesThrough(String text) {
        assertThat(filter.contains(text)).as(text).isFalse();
    }

    @Test
    void nullAndBlankPass() {
        assertThat(filter.contains(null)).isFalse();
        assertThat(filter.contains("   ")).isFalse();
        filter.check(null, "", "좋아요");
    }

    @Test
    void checkThrowsM001WithoutNamingTheWord() {
        assertThatThrownBy(() -> filter.check("좋은 모임", "씨발 모임"))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> {
                    BusinessException be = (BusinessException) e;
                    assertThat(be.getErrorCode()).isEqualTo(ErrorCode.BANNED_WORD);
                    assertThat(be.getErrorCode().getCode()).isEqualTo("M001");
                    // 목록 유출 방지 — 걸린 낱말이 문구에 없어야 한다.
                    assertThat(be.getMessage()).doesNotContain("씨발");
                });
    }

    @Test
    void composeJamoKeepsUnpairedLetters() {
        assertThat(ProfanityFilter.composeJamo("ㅅㅣㅂㅏㄹ")).isEqualTo("시발");
        assertThat(ProfanityFilter.composeJamo("ㄱㅏㅂㅏㅇ")).isEqualTo("가방");
        assertThat(ProfanityFilter.composeJamo("ㅋㅋㅋ")).isEqualTo("ㅋㅋㅋ");
        assertThat(ProfanityFilter.composeJamo("abc")).isEqualTo("abc");
    }

    @Test
    void customListsWork() {
        ProfanityFilter f = new ProfanityFilter(java.util.List.of("나쁜말"), java.util.List.of("나쁜말씨"));
        assertThat(f.contains("이건 나쁜말 이다")).isTrue();
        assertThat(f.contains("나쁜말씨가 좋다")).isFalse();
    }
}
