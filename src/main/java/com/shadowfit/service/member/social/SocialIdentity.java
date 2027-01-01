package com.shadowfit.service.member.social;

import com.shadowfit.model.member.SocialProvider;

/**
 * 제공자가 확인해 준 신원.
 *
 * @param email         제공자가 준 이메일. 동의하지 않았으면 null
 * @param emailVerified 그 이메일의 소유를 제공자가 확인했는가. false 면 그 이메일로 가입·연결하지 않는다
 */
public record SocialIdentity(SocialProvider provider, String providerUserId, String email, boolean emailVerified) {
}
