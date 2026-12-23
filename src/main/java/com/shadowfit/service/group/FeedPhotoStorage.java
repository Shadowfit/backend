package com.shadowfit.service.group;

import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 피드 공유 사진 저장소 — 로컬 디렉터리(compose 는 bind mount). {@code ReferenceVideoStorage} 와 같은 방식이고,
 * 같은 전제(단일 호스트)를 진다 — 서버가 둘이 되면 오브젝트 스토리지로 바꿔야 한다.
 *
 * <p>확장자가 아니라 <b>파일 앞 바이트</b>로 형식을 판정한다 — 이름만 .jpg 인 아무 파일이 정적 경로로
 * 서빙되는 걸 막기 위해서다. 저장 이름은 UUID 라 경로 조작·추측이 안 된다.
 */
@Slf4j
@Component
public class FeedPhotoStorage {

    static final long MAX_BYTES = 10L * 1024 * 1024;
    private static final Pattern NAME = Pattern.compile("^[0-9a-f\\-]{36}\\.(jpg|png|webp)$");

    private final Path root;

    public FeedPhotoStorage(@Value("${feed-photo.dir:./data/feed-photos}") String dir) {
        this.root = Paths.get(dir).toAbsolutePath().normalize();
    }

    /**
     * 저장하고 파일 이름(UUID.확장자)을 돌려준다.
     *
     * <p>저장 전에 메타데이터(촬영 위치·기기·시각 등)를 걷어낸다({@link ImageMetadataStripper}) — 이 사진은 인증 없는 URL 로
     * 내려가므로, 남겨 두면 URL 을 받은 누구나 촬영 위치를 꺼낼 수 있다. 구조가 깨져 못 걷어내면 저장하지 않고 거절한다.
     */
    public String store(MultipartFile file) {
        if (file == null || file.isEmpty() || file.getSize() > MAX_BYTES) {
            throw new BusinessException(ErrorCode.INVALID_FEED_PHOTO);
        }
        byte[] original;
        try (InputStream in = file.getInputStream()) {
            original = in.readNBytes((int) MAX_BYTES + 1); // 크기는 위에서 걸렀다. 선언된 크기와 실제가 달라도 상한은 지킨다
        } catch (IOException e) {
            throw new UncheckedIOException("업로드 파일 읽기 실패", e);
        }
        if (original.length > MAX_BYTES) {
            throw new BusinessException(ErrorCode.INVALID_FEED_PHOTO);
        }
        String ext = sniff(Arrays.copyOf(original, Math.min(12, original.length)))
                .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_FEED_PHOTO));
        byte[] stripped;
        try {
            stripped = ImageMetadataStripper.strip(original, ext);
        } catch (IllegalArgumentException e) {
            log.warn("피드 사진 메타데이터를 걷어낼 수 없어 거절 — ext={}, bytes={}, 이유={}", ext, original.length, e.getMessage());
            throw new BusinessException(ErrorCode.INVALID_FEED_PHOTO);
        }
        String name = UUID.randomUUID() + "." + ext;
        Path target = root.resolve(name);
        try {
            Files.createDirectories(root);
            Files.write(target, stripped);
        } catch (IOException e) {
            throw new UncheckedIOException("피드 사진 저장 실패: " + target, e);
        }
        log.info("피드 사진 저장 — name={}, bytes={} (메타데이터 제거 전 {})", name, stripped.length, original.length);
        return name;
    }

    /** 이름이 우리가 만든 형식이고 파일이 있으면 그 경로. 아니면 empty — 경로 조작(../)은 형식 검사에서 걸린다. */
    public Optional<Path> resolve(String name) {
        if (name == null || !NAME.matcher(name).matches()) {
            return Optional.empty();
        }
        Path p = root.resolve(name).normalize();
        return p.startsWith(root) && Files.isRegularFile(p) ? Optional.of(p) : Optional.empty();
    }

    /**
     * 파일을 지운다. <b>없는 파일은 성공</b>(이미 지워졌다 — 멱등)이고, 이름이 우리 형식이 아니면 건드리지 않고 넘어간다.
     * {@link #deleteQuietly} 와 달리 지우다 I/O 가 실패하면 <b>예외로 올린다</b> — 탈퇴 후 삭제를 아웃박스가 재시도하려면
     * 실패가 보여야 한다.
     */
    public void deleteOrThrow(String name) {
        Optional<Path> p = resolve(name);
        if (p.isEmpty()) {
            return;
        }
        try {
            Files.deleteIfExists(p.get());
        } catch (IOException e) {
            throw new UncheckedIOException("피드 사진 삭제 실패: " + name, e);
        }
    }

    public void deleteQuietly(String name) {
        resolve(name).ifPresent(p -> {
            try {
                Files.deleteIfExists(p);
            } catch (IOException e) {
                log.warn("피드 사진 삭제 실패 (남은 파일은 손으로 지울 것): {}", name, e);
            }
        });
    }

    public static String contentType(String name) {
        if (name.endsWith(".png")) return "image/png";
        if (name.endsWith(".webp")) return "image/webp";
        return "image/jpeg";
    }

    static Optional<String> sniff(byte[] h) {
        if (h.length >= 3 && (h[0] & 0xFF) == 0xFF && (h[1] & 0xFF) == 0xD8 && (h[2] & 0xFF) == 0xFF) {
            return Optional.of("jpg");
        }
        byte[] png = {(byte) 0x89, 'P', 'N', 'G'};
        if (h.length >= 4 && Arrays.equals(h, 0, 4, png, 0, 4)) {
            return Optional.of("png");
        }
        if (h.length >= 12 && h[0] == 'R' && h[1] == 'I' && h[2] == 'F' && h[3] == 'F'
                && h[8] == 'W' && h[9] == 'E' && h[10] == 'B' && h[11] == 'P') {
            return Optional.of("webp");
        }
        return Optional.empty();
    }
}
