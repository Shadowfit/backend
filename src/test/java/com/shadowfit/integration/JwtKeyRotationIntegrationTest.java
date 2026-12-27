package com.shadowfit.integration;

import com.shadowfit.dto.login.CustomUserInfoDto;
import com.shadowfit.dto.login.ReissueRequestDto;
import com.shadowfit.global.security.jwt.JwtKeys;
import com.shadowfit.global.security.jwt.JwtUtil;
import com.shadowfit.global.security.jwt.RefreshTokenHasher;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.RefreshToken;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.repository.member.RefreshTokenRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 키를 바꾼 뒤에도 옛 키로 로그인한 사용자가 요청하고 재발급받는다 — 설정값이 실제 빈까지 닿는지도 함께 본다. */
@SpringBootTest(properties = {
        "jwt.secondary_secret=" + JwtKeyRotationIntegrationTest.OLD,
        "jwt.secondary_secret_until=2099-01-01T00:00:00Z"})
@AutoConfigureMockMvc
@Transactional
@DisplayName("JWT 서명 키 교체 — 로그인 유지")
class JwtKeyRotationIntegrationTest {

    static final String OLD = "old-signing-key-for-rotation-test-0123456789-abcdef";

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private MemberRepository memberRepository;
    @Autowired private RefreshTokenRepository refreshTokenRepository;
    @Autowired private RefreshTokenHasher refreshTokenHasher;
    @Value("${jwt.secret}") private String current;

    private static JwtUtil only(String secret) {
        return new JwtUtil(new JwtKeys(secret, "", "", Clock.systemUTC()), 1800, 604800, Clock.systemUTC());
    }

    @Test
    @DisplayName("옛 토큰으로 요청과 재발급이 되고, 새로 받은 토큰은 새 키로만 서명돼 있다")
    void staysLoggedIn() throws Exception {
        Member member = memberRepository.saveAndFlush(Member.builder()
                .email("rotate@test.com").username("rotateuser").password("x").role(UserRole.USER).build());
        CustomUserInfoDto info = CustomUserInfoDto.builder().email(member.getEmail()).role(UserRole.USER).build();
        String oldRefresh = only(OLD).createRefreshToken(info, 0);
        refreshTokenRepository.saveAndFlush(RefreshToken.builder()
                .memberId(member.getId()).token(refreshTokenHasher.hash(oldRefresh)).build());

        mockMvc.perform(get("/blocks").header("Authorization", "Bearer " + only(OLD).createAccessToken(info)))
                .andExpect(status().isOk());

        String body = mockMvc.perform(post("/member/reissue").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new ReissueRequestDto(oldRefresh))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        for (String field : new String[]{"accessToken", "refreshToken"}) {
            String issued = objectMapper.readTree(body).get(field).asString();
            assertThat(only(current).isValidToken(issued)).isTrue();
            assertThat(only(OLD).isValidToken(issued)).isFalse();
        }
    }
}
