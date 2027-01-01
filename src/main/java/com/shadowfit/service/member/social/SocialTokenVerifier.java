package com.shadowfit.service.member.social;

import com.shadowfit.model.member.SocialProvider;

/** 앱이 SDK 로 받은 토큰을 서버가 확인한다. 앱이 보낸 값은 확인 전까지 아무것도 믿지 않는다. */
public interface SocialTokenVerifier {

    SocialProvider provider();

    /**
     * @throws com.shadowfit.global.error.BusinessException SOCIAL_TOKEN_INVALID — 우리 앱에 발급된 유효한 토큰이 아닐 때,
     *                                                      SOCIAL_LOGIN_UNAVAILABLE — 설정이 없거나 제공자에게 닿지 못할 때
     */
    SocialIdentity verify(String token);
}
