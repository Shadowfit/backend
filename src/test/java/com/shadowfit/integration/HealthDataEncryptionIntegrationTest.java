package com.shadowfit.integration;

import com.shadowfit.dto.onboarding.OnboardingRequestDto;
import com.shadowfit.global.security.crypto.HealthDataCipher;
import com.shadowfit.model.member.Member;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.service.member.HealthDataEncryptionBackfill;
import com.shadowfit.service.member.OnboardingService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class HealthDataEncryptionIntegrationTest {

    @Autowired private OnboardingService onboarding;
    @Autowired private HealthDataEncryptionBackfill backfill;
    @Autowired private HealthDataCipher cipher;
    @Autowired private MemberRepository members;
    @Autowired private JdbcTemplate jdbc;

    private Member member(String name) {
        return members.save(Member.builder().username(name).email(name + "@enc.test").password("x").build());
    }

    private Map<String, Object> row(Member m) {
        return jdbc.queryForMap("SELECT height_enc, weight_enc FROM users WHERE id = ?", m.getId());
    }

    @Test
    void 온보딩이_저장한_키와_몸무게가_암호문_열에도_들어간다() {
        Member m = member("enc-write");

        onboarding.updateOnboarding(m.getEmail(), OnboardingRequestDto.builder().height(180.0).weight(75.5).build());

        assertThat(cipher.decrypt((String) row(m).get("height_enc"))).isEqualTo(180.0);
        assertThat(cipher.decrypt((String) row(m).get("weight_enc"))).isEqualTo(75.5);
    }

    @Test
    void 채우기는_빈_행과_어긋난_행을_평문에_맞춘다() {
        Member m = member("enc-backfill");
        jdbc.update("UPDATE users SET height = 170, weight = 60 WHERE id = ?", m.getId());

        backfill.run();
        assertThat(cipher.decrypt((String) row(m).get("weight_enc"))).isEqualTo(60.0);

        // 이전 버전으로 되돌린 동안 평문만 바뀐 경우
        jdbc.update("UPDATE users SET height = NULL, weight = 65 WHERE id = ?", m.getId());
        backfill.run();

        assertThat(row(m).get("height_enc")).isNull();
        assertThat(cipher.decrypt((String) row(m).get("weight_enc"))).isEqualTo(65.0);
        assertThat(backfill.run()).isZero();
    }
}
