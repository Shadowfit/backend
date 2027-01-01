package com.shadowfit.service.member.social;

import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.model.member.SocialProvider;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 카카오 REST API — 액세스 토큰 확인과 연결 해제.
 * <a href="https://developers.kakao.com/docs/ko/kakaologin/rest-api">카카오 문서</a>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class KakaoClient implements SocialTokenVerifier {

    /** 이미 연결이 끊긴 회원에게 연결 해제를 부르면 오는 코드. 공식 문서의 해제 절에서는 확인하지 못했다. */
    private static final int NOT_LINKED = -101;

    private final SocialProperties properties;
    private final RestClient socialRestClient;
    private final ObjectMapper objectMapper;

    @Override
    public SocialProvider provider() {
        return SocialProvider.KAKAO;
    }

    @Override
    public SocialIdentity verify(String accessToken) {
        String appId = properties.getKakao().getAppId();
        if (appId.isBlank()) {
            throw new BusinessException(ErrorCode.SOCIAL_LOGIN_UNAVAILABLE);
        }
        // 🔴 app_id 를 먼저 본다. 이 검사가 없으면 «남의 카카오 앱» 이 받은 토큰으로 그 사용자의 계정에 들어올 수 있다.
        JsonNode info = get("/v1/user/access_token_info", accessToken);
        if (!appId.equals(info.path("app_id").asString(""))) {
            throw new BusinessException(ErrorCode.SOCIAL_TOKEN_INVALID);
        }
        JsonNode me = get("/v2/user/me", accessToken);
        String id = me.path("id").asString("");
        if (id.isBlank() || !id.equals(info.path("id").asString(""))) {
            throw new BusinessException(ErrorCode.SOCIAL_TOKEN_INVALID);
        }
        JsonNode account = me.path("kakao_account");
        String email = account.path("email").asString("");
        boolean verified = account.path("is_email_valid").asBoolean(false)
                && account.path("is_email_verified").asBoolean(false);
        return new SocialIdentity(SocialProvider.KAKAO, id, email.isBlank() ? null : email, verified);
    }

    /** 탈퇴한 회원의 연결을 끊는다. 실패는 예외로 올린다 — 아웃박스 발행기가 다시 시도한다. */
    public void unlink(String kakaoUserId) {
        String adminKey = properties.getKakao().getAdminKey();
        if (adminKey.isBlank()) {
            throw new IllegalStateException("KAKAO_ADMIN_KEY 가 없어 카카오 연결을 끊지 못한다");
        }
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("target_id_type", "user_id");
        form.add("target_id", kakaoUserId);
        try {
            socialRestClient.post().uri(properties.getKakao().getApiUrl() + "/v1/user/unlink")
                    .header(HttpHeaders.AUTHORIZATION, "KakaoAK " + adminKey)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve().toBodilessEntity();
        } catch (HttpClientErrorException e) {
            if (errorCode(e) != NOT_LINKED) {
                throw e;
            }
        }
    }

    private int errorCode(HttpClientErrorException e) {
        try {
            return objectMapper.readTree(e.getResponseBodyAsString()).path("code").asInt(0);
        } catch (JacksonException parse) {
            return 0;
        }
    }

    private JsonNode get(String path, String accessToken) {
        try {
            String body = socialRestClient.get().uri(properties.getKakao().getApiUrl() + path)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                    .retrieve().body(String.class);
            return objectMapper.readTree(body);
        } catch (HttpClientErrorException e) {
            // 호출 한도(429)는 토큰이 틀린 것이 아니다.
            if (e.getStatusCode().value() == 429) {
                throw new BusinessException(ErrorCode.SOCIAL_LOGIN_UNAVAILABLE);
            }
            throw new BusinessException(ErrorCode.SOCIAL_TOKEN_INVALID);
        } catch (RestClientException | JacksonException | IllegalArgumentException e) {
            log.warn("카카오 API 호출 실패 {}: {}", path, e.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.SOCIAL_LOGIN_UNAVAILABLE);
        }
    }
}
