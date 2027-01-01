package com.shadowfit.global.security.crypto;

import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HealthDataCipherTest {

    private static HealthDataCipher cipher(int fill) {
        byte[] key = new byte[32];
        key[0] = (byte) fill;
        return new HealthDataCipher(Base64.getEncoder().encodeToString(key));
    }

    @Test
    void 암호화한_값은_되돌아오고_매번_다른_암호문이다() {
        HealthDataCipher cipher = cipher(1);
        String first = cipher.encrypt(175.5);

        assertThat(first).startsWith("v1:").doesNotContain("175");
        assertThat(cipher.encrypt(175.5)).isNotEqualTo(first);
        assertThat(cipher.decrypt(first)).isEqualTo(175.5);
    }

    @Test
    void 평문_열처럼_소수_첫째_자리로_반올림한다() {
        assertThat(cipher(1).decrypt(cipher(1).encrypt(175.25))).isEqualTo(175.3);
    }

    @Test
    void null_은_null() {
        assertThat(cipher(1).encrypt(null)).isNull();
        assertThat(cipher(1).decrypt(null)).isNull();
    }

    @Test
    void 다른_키로는_못_푼다() {
        String stored = cipher(1).encrypt(70.0);

        assertThatThrownBy(() -> cipher(2).decrypt(stored)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void 길이가_32바이트가_아닌_키는_거절한다() {
        assertThatThrownBy(() -> new HealthDataCipher(Base64.getEncoder().encodeToString(new byte[16])))
                .isInstanceOf(IllegalStateException.class);
    }
}
