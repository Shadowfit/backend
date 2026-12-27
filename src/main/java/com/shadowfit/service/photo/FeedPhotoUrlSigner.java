package com.shadowfit.service.photo;

import com.shadowfit.global.security.jwt.JwtKeys;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;

/**
 * 피드 사진 주소에 만료 시각과 서명을 붙이고 확인한다 — {@code /feed-photos/이름?exp=…&sig=…}.
 *
 * <p>{@code <img>}·{@code <Image>} 는 Authorization 헤더를 못 실어 사진 경로는 로그인 없이 열려 있다. 서명이 없으면 주소가
 * 한 번 새는 것으로 누구나 계속 본다. DB 에는 서명 없는 경로를 두고, <b>응답에 실을 때마다</b> 여기서 붙인다.
 *
 * <p>만료 시각은 {@link #WINDOW} 경계에 맞춘다 — 매번 다른 주소를 주면 앱이 같은 사진을 매번 다시 받는다.
 * 그래서 주소는 발급 뒤 12~24시간 산다. Claude 선택(사용자 미확정): 12시간 — 화면을 하루에 한 번만 새로 받아도 안 깨지는 쪽.
 */
@Component
public class FeedPhotoUrlSigner {

    static final Duration WINDOW = Duration.ofHours(12);
    static final String PREFIX = "/feed-photos/";
    private static final String HMAC = "HmacSHA256";

    private final JwtKeys jwtKeys;
    private final Clock clock;
    private final ObjectMapper objectMapper;

    public FeedPhotoUrlSigner(JwtKeys jwtKeys, Clock clock, ObjectMapper objectMapper) {
        this.jwtKeys = jwtKeys;
        this.clock = clock;
        this.objectMapper = objectMapper;
    }

    /** 우리 사진 경로가 아니면(null · 외부 프로필 사진 주소) 그대로 돌려준다. */
    public String sign(String url) {
        if (url == null || !url.startsWith(PREFIX)) {
            return url;
        }
        long window = WINDOW.toSeconds();
        long exp = (clock.instant().getEpochSecond() / window + 2) * window;
        return url + "?exp=" + exp + "&sig=" + signature(jwtKeys.signing(), url.substring(PREFIX.length()), exp);
    }

    /** 이 주소가 앞으로 유효한 시간. 사진을 그보다 오래 캐시하게 두면 지운 사진만 남는다 — 주소가 바뀌면 캐시도 다시 안 쓰인다. */
    public Duration remaining(long exp) {
        return Duration.ofSeconds(Math.max(0, exp - clock.instant().getEpochSecond()));
    }

    public boolean isValid(String name, long exp, String sig) {
        return sig != null
                && clock.instant().getEpochSecond() < exp
                && jwtKeys.accepted().stream().anyMatch(jwtKey -> MessageDigest.isEqual(
                        signature(jwtKey, name, exp).getBytes(StandardCharsets.UTF_8),
                        sig.getBytes(StandardCharsets.UTF_8)));
    }

    /** 이벤트 payload(JSON 문자열) 안의 {@code photoUrl} 에 서명한다. 사진이 없거나 JSON 이 깨졌으면 그대로. */
    public String signPayload(String payload) {
        if (payload == null || !payload.contains(PREFIX)) {
            return payload;
        }
        try {
            JsonNode node = objectMapper.readTree(payload);
            if (node instanceof ObjectNode object && object.path("photoUrl").isString()) {
                object.put("photoUrl", sign(object.get("photoUrl").asString()));
                return objectMapper.writeValueAsString(object);
            }
            return payload;
        } catch (JacksonException e) {
            return payload;
        }
    }

    /** 키는 JWT 비밀값에서 용도를 섞어 만든다 — 운영에 비밀값을 하나 더 두지 않으면서, 두 서명이 서로 통하지 않게. */
    private static String signature(SecretKey jwtKey, String name, long exp) {
        SecretKeySpec key = new SecretKeySpec(hmac(jwtKey, "feed-photo-url"), HMAC);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(hmac(key, name + "\n" + exp));
    }

    private static byte[] hmac(SecretKey key, String text) {
        try {
            Mac mac = Mac.getInstance(HMAC);
            mac.init(key);
            return mac.doFinal(text.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
