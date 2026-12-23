package com.shadowfit.controller;

import com.shadowfit.service.group.FeedPhotoStorage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("피드 사진 응답 — 공유 캐시(프록시·CDN)가 담지 못하게 private")
class FeedPhotoControllerTest {

    @TempDir
    Path dir;

    @Test
    @DisplayName("Cache-Control 에 private 이 붙는다 — 지운 사진의 사본이 중간 캐시에 30일 남지 않게")
    void photoIsPrivatelyCached() throws IOException {
        String name = UUID.randomUUID() + ".jpg";
        Files.write(dir.resolve(name), new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xD9});
        FeedPhotoController controller = new FeedPhotoController(new FeedPhotoStorage(dir.toString()));

        ResponseEntity<Resource> res = controller.photo(name);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(res.getHeaders().getCacheControl()).contains("private").contains("max-age=2592000");
        assertThat(res.getHeaders().getCacheControl()).doesNotContain("public");
    }

    @Test
    @DisplayName("없는 이름은 404 (기존 동작)")
    void missingIs404() {
        FeedPhotoController controller = new FeedPhotoController(new FeedPhotoStorage(dir.toString()));

        assertThat(controller.photo(UUID.randomUUID() + ".jpg").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }
}
