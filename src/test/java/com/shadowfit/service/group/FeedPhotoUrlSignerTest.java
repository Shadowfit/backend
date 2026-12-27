package com.shadowfit.service.group;

import com.shadowfit.global.security.config.JacksonConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.util.UriComponentsBuilder;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("피드 사진 주소 서명")
class FeedPhotoUrlSignerTest {

    private static final String NAME = "11111111-2222-3333-4444-555555555555.jpg";
    private static final Instant NOW = Instant.parse("2026-12-24T03:00:00Z");

    private static FeedPhotoUrlSigner at(Instant now) {
        return new FeedPhotoUrlSigner(new com.shadowfit.global.security.jwt.JwtKeys(
                "test-secret-key-must-be-long-enough-for-hmac-sha256", "", "", java.time.Clock.systemUTC()), Clock.fixed(now, ZoneOffset.UTC), JacksonConfig.createMapper());
    }

    private static boolean opens(String url, String name, Instant when) {
        var q = UriComponentsBuilder.fromUriString(url).build().getQueryParams();
        return at(when).isValid(name, Long.parseLong(q.getFirst("exp")), q.getFirst("sig"));
    }

    @Test
    @DisplayName("발급 뒤 12시간은 열리고 24시간이 지나면 닫힌다")
    void expires() {
        for (Instant issued : new Instant[]{NOW, NOW.plus(Duration.ofHours(8)).plusSeconds(3599)}) {
            String url = at(issued).sign("/feed-photos/" + NAME);
            assertThat(opens(url, NAME, issued.plus(FeedPhotoUrlSigner.WINDOW))).isTrue();
            assertThat(opens(url, NAME, issued.plus(FeedPhotoUrlSigner.WINDOW.multipliedBy(2)))).isFalse();
        }
    }

    @Test
    @DisplayName("다른 사진 이름이나 늘린 만료 시각에는 서명이 안 통한다")
    void tamperedRejected() {
        String url = at(NOW).sign("/feed-photos/" + NAME);
        var q = UriComponentsBuilder.fromUriString(url).build().getQueryParams();
        long exp = Long.parseLong(q.getFirst("exp"));

        assertThat(at(NOW).isValid(NAME.replace('1', '2'), exp, q.getFirst("sig"))).isFalse();
        assertThat(at(NOW).isValid(NAME, exp + 1, q.getFirst("sig"))).isFalse();
        assertThat(at(NOW).isValid(NAME, exp, null)).isFalse();
    }

    @Test
    @DisplayName("같은 구간 안에서는 주소가 같다 — 앱의 이미지 캐시가 맞는다")
    void stableWithinWindow() {
        assertThat(at(NOW).sign("/feed-photos/" + NAME))
                .isEqualTo(at(NOW.plusSeconds(3600)).sign("/feed-photos/" + NAME));
    }

    @Test
    @DisplayName("사진이 없거나 외부 주소이거나 깨진 payload 는 그대로 둔다")
    void leavesOthersAlone() {
        FeedPhotoUrlSigner signer = at(NOW);

        assertThat(signer.sign(null)).isNull();
        assertThat(signer.sign("https://example.com/a.jpg")).isEqualTo("https://example.com/a.jpg");
        for (String p : new String[]{null, "{}", "{\"photoUrl\":null}", "/feed-photos/ 깨진 JSON",
                "{\"caption\":\"/feed-photos/x\",\"photoUrl\":null}"}) {
            assertThat(signer.signPayload(p)).isEqualTo(p);
        }
        assertThat(signer.signPayload("{\"caption\":\"안녕\",\"photoUrl\":\"/feed-photos/" + NAME + "\"}"))
                .contains("\"caption\":\"안녕\"").contains(NAME + "?exp=");
    }

    @Test
    @DisplayName("JWT 키를 바꿔도 옛 키로 서명한 주소는 보조 키가 끝날 때까지 열린다")
    void survivesKeyRotation() {
        String oldKey = "old-signing-key-for-rotation-test-0123456789-abcdef";
        String newKey = "new-signing-key-for-rotation-test-0123456789-abcdef";
        String until = NOW.plusSeconds(3600).toString();
        var q = UriComponentsBuilder.fromUriString(signer(oldKey, "", "", NOW).sign("/feed-photos/" + NAME)).build().getQueryParams();
        long exp = Long.parseLong(q.getFirst("exp"));

        assertThat(signer(newKey, oldKey, until, NOW).isValid(NAME, exp, q.getFirst("sig"))).isTrue();
        assertThat(signer(newKey, oldKey, until, NOW.plusSeconds(3600)).isValid(NAME, exp, q.getFirst("sig"))).isFalse();
    }

    private static FeedPhotoUrlSigner signer(String key, String secondary, String until, Instant now) {
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        return new FeedPhotoUrlSigner(new com.shadowfit.global.security.jwt.JwtKeys(key, secondary, until, clock),
                clock, JacksonConfig.createMapper());
    }
}
