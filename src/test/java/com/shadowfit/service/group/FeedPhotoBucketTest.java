package com.shadowfit.service.group;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** 가짜 S3 서버(S3Mock)에 실제 SDK 로 붙는다 — 서명·권한은 실제 AWS 에서만 확인된다. */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("피드 사진 S3 저장")
class FeedPhotoBucketTest {

    private static final String BUCKET = "feed-photos";

    @Container
    static final GenericContainer<?> S3 = new GenericContainer<>("adobe/s3mock:5.2.3")
            .withExposedPorts(9090)
            .waitingFor(Wait.forHttp("/favicon.ico").forPort(9090).withStartupTimeout(java.time.Duration.ofSeconds(180)));

    @TempDir
    Path dir;

    private S3Client client;
    private FeedPhotoStorage storage;
    private FeedPhotoBucket bucket;

    @BeforeEach
    void setUp() {
        client = S3Client.builder()
                .endpointOverride(URI.create("http://" + S3.getHost() + ":" + S3.getMappedPort(9090)))
                .forcePathStyle(true).region(Region.AP_NORTHEAST_2)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test")))
                .httpClientBuilder(UrlConnectionHttpClient.builder()).build();
        if (client.listBuckets().buckets().stream().noneMatch(b -> b.name().equals(BUCKET))) {
            client.createBucket(b -> b.bucket(BUCKET));
        }
        bucket = new FeedPhotoBucket(client, BUCKET);
        storage = new FeedPhotoStorage(dir.toString(), bucket);
    }

    @Test
    @DisplayName("올린 사진은 디스크가 아니라 S3 에 있고, 읽고 지울 수 있다")
    void storeLoadDelete() throws IOException {
        byte[] jpeg = ImageMetadataStripperTest.encode(ImageMetadataStripperTest.sample(), "jpg");

        String name = storage.store(new MockMultipartFile("photo", "a.jpg", "image/jpeg", jpeg));

        try (var files = Files.list(dir)) {
            assertThat(files).isEmpty();
        }
        assertThat(client.headObject(b -> b.bucket(BUCKET).key(name)).contentType()).isEqualTo("image/jpeg");
        assertThat(storage.load(name).orElseThrow().getInputStream().readAllBytes())
                .startsWith((byte) 0xFF, (byte) 0xD8).endsWith((byte) 0xFF, (byte) 0xD9);

        assertThat(bucket.list()).containsKey(name);
        assertThat(bucket.exists(name)).isTrue();

        storage.deleteOrThrow(name);
        assertThat(bucket.exists(name)).isFalse();
        storage.deleteOrThrow(name); // 두 번째도 성공 — 아웃박스 재시도
        assertThat(storage.load(name)).isEmpty();
    }

    @Test
    @DisplayName("S3 를 켜기 전에 디스크에 저장된 사진도 읽고 지운다")
    void oldLocalPhoto() throws IOException {
        String name = UUID.randomUUID() + ".png";
        Files.write(dir.resolve(name), new byte[]{1, 2, 3});

        assertThat(storage.load(name).orElseThrow().getContentAsByteArray()).containsExactly(1, 2, 3);
        storage.deleteOrThrow(name);
        assertThat(storage.load(name)).isEmpty();
    }

    @Test
    @DisplayName("우리 이름 형식이 아니면 S3 에 묻지 않는다")
    void foreignName() {
        assertThat(storage.load("../secret.jpg")).isEmpty();
        assertThat(storage.load(null)).isEmpty();
    }
}
