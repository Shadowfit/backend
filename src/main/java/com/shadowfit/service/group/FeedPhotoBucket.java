package com.shadowfit.service.group;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 피드 사진 S3 버킷 — {@code feed-photo.s3-bucket} 이 있을 때만 뜬다. 자격 증명은 인스턴스 역할(infra/terraform/iam.tf).
 * 버킷은 비공개다. 사진은 항상 백엔드가 서명을 확인한 뒤 내려준다.
 */
@Component
@ConditionalOnExpression("!'${feed-photo.s3-bucket:}'.isBlank()")
public class FeedPhotoBucket implements AutoCloseable {

    private final S3Client s3;
    private final String bucket;

    @org.springframework.beans.factory.annotation.Autowired
    public FeedPhotoBucket(@Value("${feed-photo.s3-bucket}") String bucket,
                           @Value("${feed-photo.s3-region}") String region) {
        // 시간 제한이 없으면 S3 가 느릴 때 요청 스레드가 묶인다. Claude 선택(사용자 미확정): 전체 20초 — 10MB 사진 한 장 몫.
        this(S3Client.builder()
                .region(Region.of(region))
                .httpClientBuilder(UrlConnectionHttpClient.builder()
                        .connectionTimeout(Duration.ofSeconds(3)).socketTimeout(Duration.ofSeconds(10)))
                .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(20)))
                .build(), bucket);
    }

    FeedPhotoBucket(S3Client s3, String bucket) {
        this.s3 = s3;
        this.bucket = bucket;
    }

    void put(String name, byte[] bytes) {
        s3.putObject(b -> b.bucket(bucket).key(name).contentType(FeedPhotoStorage.contentType(name)),
                RequestBody.fromBytes(bytes));
    }

    Optional<Resource> get(String name) {
        try {
            return Optional.of(new InputStreamResource(s3.getObject(b -> b.bucket(bucket).key(name))));
        } catch (NoSuchKeyException e) {
            return Optional.empty();
        }
    }

    public boolean exists(String name) {
        try {
            s3.headObject(b -> b.bucket(bucket).key(name));
            return true;
        } catch (NoSuchKeyException e) {
            return false;
        }
    }

    /** 버킷에 있는 모든 사진의 이름과 올린 시각 — 하루 한 번 DB 와 비교할 때만 쓴다(OrphanFileMonitor). */
    public Map<String, Instant> list() {
        Map<String, Instant> found = new HashMap<>();
        s3.listObjectsV2Paginator(b -> b.bucket(bucket)).contents().forEach(o -> found.put(o.key(), o.lastModified()));
        return found;
    }

    /** 없는 키도 성공이다(S3 동작) — 재시도해도 된다. */
    void delete(String name) {
        s3.deleteObject(b -> b.bucket(bucket).key(name));
    }

    @Override
    public void close() {
        s3.close();
    }
}
