package com.shadowfit.integration;

import com.jayway.jsonpath.JsonPath;
import com.shadowfit.model.member.Member;
import com.shadowfit.model.member.PasswordResetCode;
import com.shadowfit.model.member.UserRole;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.repository.member.PasswordResetCodeRepository;
import com.shadowfit.repository.member.RefreshTokenRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.LocalDateTime;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 비밀번호 재설정(문서 41) — HTTP 로 통째로. 메일 발송기만 가짜다. 지키는 것:
 * ① 메일의 코드로 바꾸면 새 비밀번호로만 로그인되고, 이미 받은 access·refresh 는 끊기고, 코드는 한 번만 쓴다
 * ② 가입하지 않은 이메일·관리자도 응답은 같고 메일은 안 나간다 ③ 틀린 코드는 5번까지 — 그 뒤에는 맞는 코드도 안 된다
 * ④ 지난 코드·새로 받기 전의 코드는 안 된다 ⑤ 같은 이메일은 60초에 한 번 ⑥ 발송이 실패해도 응답은 같다
 * ⑦ 바꾸기 전에 읽은 회원을 뒤늦게 저장해도 옛 비밀번호로 돌아가지 않는다
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:password_reset;MODE=MySQL;IGNORECASE=TRUE;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "spring.mail.host=localhost",
        "management.health.mail.enabled=false", // main 의 application.yml 과 같게 — 시험용 yml 이 그 파일을 가린다
        "password-reset.mail-from=no-reply@example.test",
        "scheduling.enabled=false",
        "spring.grpc.server.enabled=false"
})
@DisplayName("비밀번호 재설정 통합테스트 (문서 41)")
class PasswordResetIntegrationTest {

    private static final AtomicInteger NEXT = new AtomicInteger(1);
    private static final String OLD = "password123";
    private static final String NEW = "new-password456";

    @Autowired private MockMvc mockMvc;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private MemberRepository memberRepository;
    @Autowired private RefreshTokenRepository refreshTokenRepository;
    @Autowired private PasswordResetCodeRepository codeRepository;
    @MockitoBean private JavaMailSender mailSender;

    private Member member;
    private String email;

    @BeforeEach
    void setUp() {
        member = save(UserRole.USER);
        email = member.getEmail();
    }

    @AfterEach
    void tearDown() {
        codeRepository.deleteAll();
        refreshTokenRepository.deleteAll();
        memberRepository.deleteAll();
    }

    @Test
    @DisplayName("① 코드로 바꾸면 새 비밀번호로만 로그인되고, 전에 받은 토큰은 끊기고, 코드는 다시 못 쓴다")
    void resetChangesPasswordAndEndsSessions() throws Exception {
        String login = login(OLD).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String access = JsonPath.read(login, "$.accessToken");
        String refresh = JsonPath.read(login, "$.refreshToken");
        mine(access).andExpect(status().isOk());
        Thread.sleep(1100); // 토큰의 발급 시각이 초 단위라, 같은 초에 바꾸면 전 토큰으로 안 보인다

        String code = requestCode();
        reset(code, NEW).andExpect(status().isNoContent());

        mine(access).andExpect(status().isUnauthorized());
        send("/member/reissue", "{\"refreshToken\":\"" + refresh + "\"}").andExpect(status().isUnauthorized());
        login(OLD).andExpect(status().isUnauthorized());
        String fresh = JsonPath.read(login(NEW).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.accessToken");
        mine(fresh).andExpect(status().isOk());
        reset(code, "another-789").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("A010"));
    }

    @Test
    @DisplayName("② 가입하지 않은 이메일과 관리자도 응답은 같고 메일은 안 나간다")
    void unknownAndAdminLookTheSame() throws Exception {
        String unknown = "nobody" + NEXT.getAndIncrement() + "@example.test";
        request(unknown).andExpect(status().isNoContent());
        request(save(UserRole.ADMIN).getEmail()).andExpect(status().isNoContent());
        verify(mailSender, after(1500).never()).send(any(SimpleMailMessage.class));

        send("/member/password/reset", body(unknown, "123456", NEW))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("A010"));
        // 한도도 똑같이 걸린다
        request(unknown).andExpect(status().isTooManyRequests());
    }

    @Test
    @DisplayName("③ 틀린 코드는 5번까지 — 그 뒤에는 맞는 코드도 안 되고 비밀번호는 그대로다")
    void attemptsAreLimited() throws Exception {
        String code = requestCode();
        String wrong = code.equals("000000") ? "000001" : "000000";
        for (int i = 0; i < 5; i++) {
            reset(wrong, NEW).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("A010"));
        }
        reset(code, NEW).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("A010"));
        login(OLD).andExpect(status().isOk());
    }

    @Test
    @DisplayName("④ 지난 코드는 안 된다")
    void expiredCodeFails() throws Exception {
        codeRepository.saveAndFlush(new PasswordResetCode(member.getId(), passwordEncoder.encode("123456"),
                LocalDateTime.now().minusSeconds(1), 0));
        reset("123456", NEW).andExpect(status().isBadRequest());
        // 새 코드가 옛 코드와 시도 횟수를 덮어쓴다
        String code = requestCode();
        assertThat(codeRepository.findAll()).singleElement().satisfies(c -> assertThat(c.getAttempts()).isZero());
        reset(code, NEW).andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("⑤ 같은 이메일은 60초에 한 번 — 대소문자를 바꿔도 같다. 형식이 틀린 입력은 400")
    void requestIsThrottled() throws Exception {
        request(email).andExpect(status().isNoContent());
        verify(mailSender, timeout(5000)).send(any(SimpleMailMessage.class)); // 뒤에서 나가는 메일이 다음 시험으로 넘어가지 않게
        request(email.toUpperCase()).andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "60")).andExpect(jsonPath("$.code").value("A008"));
        request("not-an-email").andExpect(status().isBadRequest());
        reset("12345", NEW).andExpect(status().isBadRequest());
        reset("123456", "short").andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("⑥ 메일 발송이 실패해도 응답은 같다 — 가입 여부가 드러나지 않게")
    void mailFailureIsNotVisible() throws Exception {
        doThrow(new MailSendException("down")).when(mailSender).send(any(SimpleMailMessage.class));
        request(email).andExpect(status().isNoContent());
        verify(mailSender, timeout(5000)).send(any(SimpleMailMessage.class));
        login(OLD).andExpect(status().isOk());
    }

    @Test
    @DisplayName("⑦ 바꾸기 전에 읽은 회원을 뒤늦게 저장해도 옛 비밀번호로 돌아가지 않는다")
    void staleSaveDoesNotRestoreOldPassword() throws Exception {
        Member stale = memberRepository.findById(member.getId()).orElseThrow();
        reset(requestCode(), NEW).andExpect(status().isNoContent());
        stale.completeOnboarding();
        memberRepository.saveAndFlush(stale);
        login(OLD).andExpect(status().isUnauthorized());
        login(NEW).andExpect(status().isOk());
    }

    private String requestCode() throws Exception {
        clearInvocations(mailSender);
        request(email).andExpect(status().isNoContent());
        ArgumentCaptor<SimpleMailMessage> sent = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender, timeout(5000)).send(sent.capture());
        assertThat(sent.getValue().getTo()).containsExactly(email);
        assertThat(sent.getValue().getFrom()).isEqualTo("no-reply@example.test");
        Matcher code = Pattern.compile("코드: (\\d{6})\\b").matcher(sent.getValue().getText());
        assertThat(code.find()).isTrue();
        return code.group(1);
    }

    private ResultActions request(String to) throws Exception {
        return send("/member/password/reset-request", "{\"email\":\"" + to + "\"}");
    }

    private ResultActions reset(String code, String password) throws Exception {
        return send("/member/password/reset", body(email, code, password));
    }

    private static String body(String email, String code, String password) {
        return "{\"email\":\"%s\",\"code\":\"%s\",\"newPassword\":\"%s\"}".formatted(email, code, password);
    }

    private ResultActions login(String password) throws Exception {
        return send("/member/login", "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}");
    }

    private ResultActions mine(String token) throws Exception {
        return mockMvc.perform(get("/groups/mine").header("Authorization", "Bearer " + token));
    }

    private ResultActions send(String path, String json) throws Exception {
        String ip = "10.41.0." + (NEXT.getAndIncrement() % 250 + 1); // IP 한도(분당 60)에 시험끼리 걸리지 않게
        return mockMvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(json)
                .with(r -> { r.setRemoteAddr(ip); return r; }));
    }

    private Member save(UserRole role) {
        int n = NEXT.getAndIncrement();
        return memberRepository.saveAndFlush(Member.builder().username("pr-" + n).email("pr" + n + "@example.test")
                .password(passwordEncoder.encode(OLD)).role(role).build());
    }
}
