package com.shadowfit.controller;

import com.shadowfit.global.security.config.JacksonConfig;
import com.shadowfit.service.photo.FeedPhotoStorage;
import com.shadowfit.service.photo.FeedPhotoUrlSigner;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("피드 사진 응답 — 공유 캐시(프록시·CDN)가 담지 못하게 private")
class FeedPhotoControllerTest {

    @TempDir
    Path dir;

    private final FeedPhotoUrlSigner signer =
            new FeedPhotoUrlSigner(new com.shadowfit.global.security.jwt.JwtKeys(
                "test-secret-key-must-be-long-enough-for-hmac-sha256", "", "", java.time.Clock.systemUTC()), Clock.systemUTC(), JacksonConfig.createMapper());

    private FeedPhotoController controller() {
        return new FeedPhotoController(new FeedPhotoStorage(dir.toString()), signer);
    }

    /** 서명된 주소를 그대로 연 것과 같다. */
    private ResponseEntity<Resource> open(String name) {
        var query = UriComponentsBuilder.fromUriString(signer.sign("/feed-photos/" + name)).build().getQueryParams();
        return controller().photo(name, Long.parseLong(query.getFirst("exp")), query.getFirst("sig"));
    }

    @Test
    @DisplayName("Cache-Control 에 private 이 붙는다 — 지운 사진의 사본이 중간 캐시에 남지 않게")
    void photoIsPrivatelyCached() throws IOException {
        String name = UUID.randomUUID() + ".jpg";
        Files.write(dir.resolve(name), new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xD9});

        ResponseEntity<Resource> res = open(name);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(res.getHeaders().getCacheControl()).contains("private");
        // 서명 주소의 남은 시간까지만 — 길어야 24시간이다.
        String maxAge = res.getHeaders().getCacheControl().replaceAll(".*max-age=(\\d+).*", "$1");
        assertThat(Long.parseLong(maxAge)).isBetween(1L, 24 * 3600L);
        assertThat(res.getHeaders().getCacheControl()).doesNotContain("public");
    }

    @Test
    @DisplayName("없는 이름은 404 (기존 동작)")
    void missingIs404() {
        assertThat(open(UUID.randomUUID() + ".jpg").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    @DisplayName("서명이 없으면 사진이 있어도 403")
    void unsignedIs403() throws IOException {
        String name = UUID.randomUUID() + ".jpg";
        Files.write(dir.resolve(name), new byte[]{1});

        assertThat(controller().photo(name, 0, null).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }
}
