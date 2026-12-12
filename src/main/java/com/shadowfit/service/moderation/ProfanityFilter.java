package com.shadowfit.service.moderation;

import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 금칙어 필터 (문서 40 R5) — 남에게 보이는 글을 저장할 때 금칙어가 있으면 400 {@code M001} 로 거절한다.
 *
 * <p>대상: 가입 닉네임, 모임 이름·설명, 공유 캡션, 피드 응원, 친구 응원. 사진은 보지 않는다(신고로만 다룬다).
 *
 * <p>비교는 정규화한 글자끼리의 <b>부분 일치</b>다. 정규화는 이 순서다.
 * <ol>
 *   <li>NFKC — 전각 글자(ｆｕｃｋ)·호환 글자를 보통 글자로(한글 낱자만 빼고, {@link #nfkcExceptJamo})</li>
 *   <li>소문자</li>
 *   <li>특수문자·숫자·이모지 제거 — «씨.발», «씨1발» 이 «씨발» 이 된다</li>
 *   <li>한 글자짜리 낱말이 이어지면 붙임 — «씨 발» 이 «씨발» 이 된다(두 글자 이상 낱말 사이 공백은 지킨다, {@link #normalize})</li>
 *   <li>낱자 결합 — «ㅅㅣㅂㅏㄹ» 처럼 자음·모음을 따로 친 것을 «시발» 로 합친다</li>
 * </ol>
 * 그다음 허용 낱말(«시발점» 등)을 먼저 지우고 금칙어를 찾는다.
 *
 * <p>🔴 <b>응답에 어느 낱말이 걸렸는지 싣지 않는다</b> — 실으면 목록을 하나씩 캐낼 수 있다.
 *
 * <p>한계: 우회 표현(비슷한 글자 바꾸기, 영어 발음 표기 등)을 다 막지 못한다. 필터는 1차 장치이고 신고가 2차다.
 */
@Component
public class ProfanityFilter {

    private final List<String> banned;
    private final List<String> allowed;

    public ProfanityFilter() {
        this(load("moderation/banned-words.txt"), load("moderation/allowed-words.txt"));
    }

    ProfanityFilter(List<String> banned, List<String> allowed) {
        this.banned = banned.stream().map(ProfanityFilter::normalize).filter(w -> !w.isEmpty()).distinct().toList();
        // 긴 허용 낱말부터 지운다 — 짧은 것이 긴 것의 일부를 먼저 먹지 않게.
        this.allowed = allowed.stream().map(ProfanityFilter::normalize).filter(w -> !w.isEmpty()).distinct()
                .sorted(Comparator.comparingInt(String::length).reversed()).toList();
    }

    /** 금칙어가 있으면 true. null·빈 글은 false. */
    public boolean contains(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String s = normalize(text);
        for (String ok : allowed) {
            s = s.replace(ok, " ");
        }
        for (String word : banned) {
            if (s.contains(word)) {
                return true;
            }
        }
        return false;
    }

    /** 금칙어가 있으면 {@link ErrorCode#BANNED_WORD} 로 거절한다. 여러 칸을 한 번에 넘겨도 된다. */
    public void check(String... texts) {
        for (String t : texts) {
            if (contains(t)) {
                throw new BusinessException(ErrorCode.BANNED_WORD);
            }
        }
    }

    /**
     * 정규화한 «낱말들» 을 공백 하나로 이어 돌려준다. 금칙어는 공백이 없으므로 낱말 하나 안에서만 걸린다.
     *
     * <p>🔴 <b>공백을 통째로 지우지 않는다.</b> 지우면 «다시 발목이» 가 «다시발목이» 가 되어 «시발» 에 걸린다.
     * 대신 <b>한 글자짜리 낱말이 이어진 것만</b> 붙인다 — «씨 발», «ㅅ ㅣ ㅂ ㅏ ㄹ» 같은 띄어 쓰기 우회는 잡고,
     * 두 글자 이상 낱말 사이의 경계는 지킨다.
     */
    static String normalize(String text) {
        String s = nfkcExceptJamo(text).toLowerCase(Locale.ROOT);
        StringBuilder kept = new StringBuilder(s.length());
        s.codePoints().forEach(cp -> {
            if (Character.isLetter(cp)) {
                kept.appendCodePoint(cp);
            } else if (Character.isWhitespace(cp)) {
                kept.append(' ');
            }
            // 그 밖(특수문자·숫자·이모지)은 지운다 — «씨.발», «씨1발» 이 붙는다.
        });
        StringBuilder out = new StringBuilder(kept.length());
        StringBuilder singles = new StringBuilder();
        for (String token : kept.toString().trim().split(" +")) {
            if (token.isEmpty()) {
                continue;
            }
            // 낱자를 먼저 합쳐 본다 — «ㅆㅣ ㅂㅏㄹ» 은 합치면 한 글자씩(«씨», «발»)이라 아래에서 붙는다.
            String composed = composeJamo(token);
            if (composed.codePointCount(0, composed.length()) == 1) {
                singles.append(composed);
                continue;
            }
            flush(out, singles);
            append(out, composed);
        }
        flush(out, singles);
        return out.toString();
    }

    /**
     * NFKC 를 하되 <b>호환 자모(ㄱ~ㅣ, U+3131~U+318E)는 그대로 둔다.</b> NFKC 는 이것을 조합용 자모(U+1100 대)로 바꿔
     * 아래 {@link #composeJamo} 가 못 알아보고, 받침 자리의 ㄹ 을 첫소리 ᄅ 로 바꿔 «ㅅㅣㅂㅏㄹ» 이 «시바ᄅ» 로 남는다.
     */
    private static String nfkcExceptJamo(String text) {
        StringBuilder out = new StringBuilder(text.length());
        text.codePoints().forEach(cp -> {
            if (cp >= 0x3131 && cp <= 0x318E) {
                out.appendCodePoint(cp);
            } else {
                out.append(Normalizer.normalize(new String(Character.toChars(cp)), Normalizer.Form.NFKC));
            }
        });
        // 조합용 자모로 들어온 글(드물다)은 NFC 가 글자로 합친다. 호환 자모는 NFC 가 건드리지 않는다.
        return Normalizer.normalize(out, Normalizer.Form.NFC);
    }

    private static void flush(StringBuilder out, StringBuilder singles) {
        if (!singles.isEmpty()) {
            append(out, singles.toString());
            singles.setLength(0);
        }
    }

    private static void append(StringBuilder out, String token) {
        if (!out.isEmpty()) {
            out.append(' ');
        }
        out.append(composeJamo(token));
    }

    // --- 낱자 결합 -------------------------------------------------------------------------

    private static final String CHO = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ";
    private static final String JUNG = "ㅏㅐㅑㅒㅓㅔㅕㅖㅗㅘㅙㅚㅛㅜㅝㅞㅟㅠㅡㅢㅣ";
    // 받침 자리(0 은 받침 없음). 겹받침(ㄳ 등)은 따로 치는 일이 드물어 홑받침만 합친다.
    private static final String JONG = "\0ㄱㄲㄳㄴㄵㄶㄷㄹㄺㄻㄼㄽㄾㄿㅀㅁㅂㅄㅅㅆㅇㅈㅊㅋㅌㅍㅎ";

    /** 호환 자모(ㅅ U+3145 등)로 «자음+모음(+받침)» 이 이어지면 한 글자로 합친다. 짝이 없는 낱자는 그대로 둔다(«ㅅㅂ»). */
    static String composeJamo(String s) {
        StringBuilder out = new StringBuilder(s.length());
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            int cho = CHO.indexOf(c);
            int jung = i + 1 < s.length() ? JUNG.indexOf(s.charAt(i + 1)) : -1;
            if (cho < 0 || jung < 0) {
                out.append(c);
                i++;
                continue;
            }
            int jong = 0;
            int used = 2;
            if (i + 2 < s.length()) {
                int candidate = JONG.indexOf(s.charAt(i + 2));
                boolean nextIsVowel = i + 3 < s.length() && JUNG.indexOf(s.charAt(i + 3)) >= 0;
                // 다음 글자가 모음이면 이 자음은 다음 글자의 첫소리다(«ㅅㅣㅂㅏㄹ» 의 ㅂ).
                if (candidate > 0 && !nextIsVowel) {
                    jong = candidate;
                    used = 3;
                }
            }
            out.append((char) (0xAC00 + (cho * 21 + jung) * 28 + jong));
            i += used;
        }
        return out.toString();
    }

    private static List<String> load(String path) {
        try (var in = new ClassPathResource(path).getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines()
                    .map(line -> {
                        int hash = line.indexOf('#');
                        return (hash >= 0 ? line.substring(0, hash) : line).strip();
                    })
                    .filter(line -> !line.isEmpty())
                    .toList();
        } catch (IOException e) {
            // 목록이 없으면 기동부터 실패시킨다 — 조용히 «아무것도 안 걸러짐» 으로 뜨면 모른다.
            throw new UncheckedIOException("금칙어 목록을 읽지 못했습니다: " + path, e);
        }
    }
}
