package com.shadowfit.integration;

import com.jayway.jsonpath.JsonPath;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.SocialProvider;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.model.outbox.OutboxEventType;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.repository.member.SocialAccountRepository;
import com.shadowfit.repository.outbox.OutboxEventRepository;
import com.shadowfit.service.member.social.GoogleTokenVerifier;
import com.shadowfit.service.member.social.KakaoClient;
import com.shadowfit.service.member.social.SocialIdentity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 소셜 로그인 — HTTP 로 통째로. 제공자 토큰 검증만 가짜다(검증 자체는 SocialTokenVerifierTest). */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "scheduling.enabled=false")
@DisplayName("구글·카카오 로그인 통합테스트")
class SocialAuthIntegrationTest {

    private static final AtomicInteger NEXT = new AtomicInteger(1);
    private static final String PASSWORD = "password123";

    @Autowired private MockMvc mockMvc;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private MemberRepository memberRepository;
    @Autowired private SocialAccountRepository socialAccountRepository;
    @Autowired private OutboxEventRepository outboxRepository;
    @MockitoBean private GoogleTokenVerifier google;
    @MockitoBean private KakaoClient kakao;

    private int n;
    private String email;

    @BeforeEach
    void setUp() {
        n = NEXT.getAndIncrement();
        email = "social" + n + "@example.com";
        when(google.provider()).thenReturn(SocialProvider.GOOGLE);
        when(kakao.provider()).thenReturn(SocialProvider.KAKAO);
        when(google.verify("g")).thenReturn(new SocialIdentity(SocialProvider.GOOGLE, "g-" + n, email, true));
        when(kakao.verify("k")).thenReturn(new SocialIdentity(SocialProvider.KAKAO, "900" + n, email, true));
    }

    @Test
    @DisplayName("처음 → 가입 안내, 가입하면 비밀번호 없는 USER 가 생기고 다음부터 바로 로그인된다")
    void signupThenLogin() throws Exception {
        social("login", "GOOGLE", "g", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SIGNUP_REQUIRED"))
                .andExpect(jsonPath("$.email").value(email))
                .andExpect(jsonPath("$.accessToken").doesNotExist());

        String body = signup("g").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("LOGGED_IN"))
                .andExpect(jsonPath("$.role").value("USER"))
                .andReturn().getResponse().getContentAsString();
        Member member = memberRepository.findByEmail(email).orElseThrow();
        assertThat(member.getPassword()).isNull();

        mockMvc.perform(get("/member/onboarding/" + email)
                        .header("Authorization", "Bearer " + JsonPath.<String>read(body, "$.accessToken")))
                .andExpect(status().isOk());
        social("login", "GOOGLE", "g", "").andExpect(jsonPath("$.status").value("LOGGED_IN"));
    }

    @Test
    @DisplayName("소셜 전용 계정에 비밀번호 로그인 — 일반 실패와 같다")
    void passwordLogin_onSocialOnlyAccount_fails() throws Exception {
        signup("g").andExpect(status().isOk());

        mockMvc.perform(post("/member/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"anything1\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("A005"));
    }

    @Test
    @DisplayName("같은 이메일의 비밀번호 계정에는 자동으로 붙지 않고, 비밀번호가 맞아야 연결된다")
    void existingAccount_requiresPasswordToLink() throws Exception {
        Member member = save();

        social("login", "GOOGLE", "g", "").andExpect(jsonPath("$.status").value("LINK_REQUIRED"))
                .andExpect(jsonPath("$.hasPassword").value(true))
                .andExpect(jsonPath("$.accessToken").doesNotExist());
        signup("g").andExpect(jsonPath("$.code").value("U003"));
        social("link", "GOOGLE", "g", ",\"password\":\"wrong-password\"")
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("A005"));
        assertThat(socialAccountRepository.findAllByMemberId(member.getId())).isEmpty();

        social("link", "GOOGLE", "g", ",\"password\":\"" + PASSWORD + "\"")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("LOGGED_IN"));
        social("login", "GOOGLE", "g", "").andExpect(jsonPath("$.status").value("LOGGED_IN"));
    }

    @Test
    @DisplayName("소셜 전용 계정과 같은 이메일의 다른 소셜 — 붙이지 않고 연결된 수단을 알려 준다")
    void otherProvider_onSocialOnlyAccount_isNotLinked() throws Exception {
        signup("g").andExpect(status().isOk());

        social("login", "KAKAO", "k", "").andExpect(jsonPath("$.status").value("LINK_REQUIRED"))
                .andExpect(jsonPath("$.hasPassword").value(false))
                .andExpect(jsonPath("$.linkedProviders[0]").value("GOOGLE"));
        social("link", "KAKAO", "k", ",\"password\":\"anything1\"").andExpect(jsonPath("$.code").value("A005"));
    }

    @Test
    @DisplayName("확인되지 않은 이메일 — 가입·연결하지 않는다")
    void unverifiedEmail_rejected() throws Exception {
        save();
        when(google.verify("g")).thenReturn(new SocialIdentity(SocialProvider.GOOGLE, "g-" + n, email, false));

        social("login", "GOOGLE", "g", "").andExpect(jsonPath("$.code").value("A013"));
        signup("g").andExpect(jsonPath("$.code").value("A013"));
        social("link", "GOOGLE", "g", ",\"password\":\"" + PASSWORD + "\"").andExpect(jsonPath("$.code").value("A013"));
    }

    @Test
    @DisplayName("카카오 회원이 탈퇴하면 연결 정보가 지워지고 연결 해제 이벤트가 남는다")
    void withdrawal_enqueuesKakaoUnlink() throws Exception {
        String body = signup("KAKAO", "k").andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        Long memberId = memberRepository.findByEmail(email).orElseThrow().getId();

        mockMvc.perform(delete("/member/" + email)
                        .header("Authorization", "Bearer " + JsonPath.<String>read(body, "$.accessToken")))
                .andExpect(status().isNoContent());

        assertThat(socialAccountRepository.findAllByMemberId(memberId)).isEmpty();
        assertThat(outboxRepository.findAll())
                .filteredOn(e -> e.getEventType() == OutboxEventType.UNLINK_KAKAO && e.getAggregateId().equals(memberId))
                .singleElement()
                .satisfies(e -> assertThat(e.getPayload()).isEqualTo("{\"kakaoUserId\":\"900" + n + "\"}"));
    }

    private ResultActions social(String path, String provider, String token, String extra) throws Exception {
        return mockMvc.perform(post("/member/oauth/" + path).contentType(MediaType.APPLICATION_JSON)
                .content("{\"provider\":\"" + provider + "\",\"token\":\"" + token + "\"" + extra + "}"));
    }

    private ResultActions signup(String token) throws Exception {
        return signup("GOOGLE", token);
    }

    private ResultActions signup(String provider, String token) throws Exception {
        return social("signup", provider, token, ",\"username\":\"nick" + n + "\",\"birthDate\":\"2000-01-01\"");
    }

    private Member save() {
        return memberRepository.save(Member.builder().email(email).username("local" + n)
                .password(passwordEncoder.encode(PASSWORD)).role(UserRole.USER).build());
    }
}
