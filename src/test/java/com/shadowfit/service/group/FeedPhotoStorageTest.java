package com.shadowfit.service.group;

import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("피드 사진 저장 — 저장된 파일에는 촬영 위치 같은 메타데이터가 없다")
class FeedPhotoStorageTest {

    @TempDir
    Path dir;

    @Test
    @DisplayName("EXIF 가 든 JPEG 를 올리면 저장된 파일에서는 빠져 있다")
    void storedFileHasNoMetadata() throws IOException {
        FeedPhotoStorage storage = new FeedPhotoStorage(dir.toString());
        String locationMark = "MARK-GPS-37.5665N-126.9780E";
        byte[] upload = ImageMetadataStripperTest.injectAfterSoi(
                ImageMetadataStripperTest.encode(ImageMetadataStripperTest.sample(), "jpg"),
                ImageMetadataStripperTest.exifApp1(1, locationMark));

        String name = storage.store(new MockMultipartFile("photo", "a.jpg", "image/jpeg", upload));

        byte[] stored = Files.readAllBytes(storage.resolve(name).orElseThrow());
        assertThat(ImageMetadataStripperTest.contains(stored, locationMark)).isFalse();
        assertThat(ImageMetadataStripperTest.contains(upload, locationMark)).isTrue();
        assertThat(name).endsWith(".jpg");
    }

    @Test
    @DisplayName("구조가 깨져 메타데이터를 못 걷어내면 저장하지 않고 G014 로 거절한다")
    void malformedRejectedAndNotStored() throws IOException {
        FeedPhotoStorage storage = new FeedPhotoStorage(dir.toString());
        byte[] truncated = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE1, 0x7F, 0x7F, 'E', 'x', 'i', 'f', 0, 0};

        assertThatThrownBy(() -> storage.store(new MockMultipartFile("photo", "a.jpg", "image/jpeg", truncated)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_FEED_PHOTO);
        try (var files = Files.list(dir)) {
            assertThat(files.count()).as("거절한 업로드는 디스크에 남지 않는다").isZero();
        }
    }

    @Test
    @DisplayName("이미지가 아니면 형식 판정에서 거절한다(기존 동작)")
    void nonImageRejected() {
        FeedPhotoStorage storage = new FeedPhotoStorage(dir.toString());
        byte[] text = "<script>alert(1)</script>".getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> storage.store(new MockMultipartFile("photo", "evil.jpg", "image/jpeg", text)))
                .isInstanceOf(BusinessException.class);
    }
}
