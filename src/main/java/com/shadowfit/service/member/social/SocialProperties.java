package com.shadowfit.service.member.social;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.List;

/** 비워 두면 그 제공자의 로그인은 503 으로 답한다 — 콘솔 등록 전에도 서버는 뜬다. */
@Component
@ConfigurationProperties(prefix = "social")
@Getter
@Setter
public class SocialProperties {

    private final Google google = new Google();
    private final Kakao kakao = new Kakao();

    @Getter
    @Setter
    public static class Google {
        /** ID 토큰의 {@code aud} 로 받아들일 OAuth 클라이언트 ID. */
        private List<String> clientIds = List.of();
        private String jwksUrl = "https://www.googleapis.com/oauth2/v3/certs";
    }

    @Getter
    @Setter
    public static class Kakao {
        /** 카카오 콘솔의 앱 ID(숫자). 다른 앱에 발급된 토큰을 거른다. */
        private String appId = "";
        /** 탈퇴 때 연결 해제에 쓴다. */
        private String adminKey = "";
        private String apiUrl = "https://kapi.kakao.com";
    }
}
