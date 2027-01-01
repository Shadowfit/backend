package com.shadowfit.global.security.crypto;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

/**
 * 키·몸무게 암호화(AES-256-GCM, docs/decisions/pii-column-encryption.md).
 * 저장 형식은 {@code v1:Base64(IV 12바이트 | 암호문 | 태그)} — 앞의 v1 은 키를 바꿀 때 가리는 데 쓴다.
 *
 * <p>🔴 키를 잃으면 암호문은 백업에서도 되살릴 수 없다.
 */
@Component
public class HealthDataCipher {

    private static final String PREFIX = "v1:";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecretKey key;
    private final SecureRandom random = new SecureRandom();

    public HealthDataCipher(@Value("${app.health-data.key}") String base64Key) {
        byte[] raw = Base64.getDecoder().decode(base64Key.trim());
        if (raw.length != 32) {
            throw new IllegalStateException("HEALTH_DATA_KEY 는 Base64 로 적은 32바이트여야 합니다");
        }
        this.key = new SecretKeySpec(raw, "AES");
    }

    /** null 은 null. 평문 열 {@code DECIMAL(5,1)} 과 같은 값이 되도록 소수 첫째 자리에서 반올림한다. */
    public String encrypt(Double value) {
        if (value == null) return null;
        byte[] plain = BigDecimal.valueOf(value).setScale(1, RoundingMode.HALF_UP).toPlainString()
                .getBytes(StandardCharsets.US_ASCII);
        byte[] iv = new byte[IV_BYTES];
        random.nextBytes(iv);
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] body = cipher.doFinal(plain);
            byte[] out = Arrays.copyOf(iv, IV_BYTES + body.length);
            System.arraycopy(body, 0, out, IV_BYTES, body.length);
            return PREFIX + Base64.getEncoder().encodeToString(out);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("건강정보 암호화 실패", e);
        }
    }

    /** @throws IllegalStateException 키가 다르거나 암호문이 손상된 경우 */
    public Double decrypt(String stored) {
        if (stored == null) return null;
        if (!stored.startsWith(PREFIX)) {
            throw new IllegalStateException("알 수 없는 암호문 형식");
        }
        try {
            byte[] in = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, in, 0, IV_BYTES));
            byte[] plain = cipher.doFinal(in, IV_BYTES, in.length - IV_BYTES);
            return Double.valueOf(new String(plain, StandardCharsets.US_ASCII));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("건강정보 복호화 실패", e);
        }
    }
}
