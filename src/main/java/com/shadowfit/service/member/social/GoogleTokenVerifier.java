package com.shadowfit.service.member.social;

import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.model.member.SocialProvider;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.LocatorAdapter;
import io.jsonwebtoken.ProtectedHeader;
import io.jsonwebtoken.security.Jwk;
import io.jsonwebtoken.security.Jwks;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.security.Key;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * 구글 ID 토큰 검증 — 서명(구글 공개키)·{@code iss}·{@code aud}·{@code exp}.
 * <a href="https://developers.google.com/identity/gsi/web/guides/verify-google-id-token">구글 문서</a>
 */
@Slf4j
@Component
public class GoogleTokenVerifier implements SocialTokenVerifier {

    private static final Set<String> ISSUERS = Set.of("accounts.google.com", "https://accounts.google.com");
    /** 모르는 kid 를 담은 토큰을 계속 보내 구글을 두드리게 하지 못하도록, 다시 받는 간격의 하한. */
    private static final Duration MIN_REFETCH = Duration.ofMinutes(1);

    private final SocialProperties properties;
    private final RestClient restClient;
    private final Clock clock;

    private volatile Map<String, Key> keys = Map.of();
    private Instant fetchedAt = Instant.MIN;

    public GoogleTokenVerifier(SocialProperties properties, RestClient socialRestClient, Clock clock) {
        this.properties = properties;
        this.restClient = socialRestClient;
        this.clock = clock;
    }

    @Override
    public SocialProvider provider() {
        return SocialProvider.GOOGLE;
    }

    @Override
    public SocialIdentity verify(String token) {
        var clientIds = properties.getGoogle().getClientIds().stream().filter(id -> !id.isBlank()).toList();
        if (clientIds.isEmpty()) {
            throw new BusinessException(ErrorCode.SOCIAL_LOGIN_UNAVAILABLE);
        }
        Claims claims;
        try {
            claims = Jwts.parser()
                    .keyLocator(new LocatorAdapter<Key>() {
                        @Override
                        protected Key locate(ProtectedHeader header) {
                            return keyFor(header.getKeyId());
                        }
                    })
                    .clock(() -> Date.from(clock.instant()))
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();
        } catch (JwtException | IllegalArgumentException e) {
            throw new BusinessException(ErrorCode.SOCIAL_TOKEN_INVALID);
        }
        // exp 는 파서가 «있으면» 검사한다 — 없는 토큰은 받지 않는다.
        if (claims.getExpiration() == null || !ISSUERS.contains(claims.getIssuer())
                || claims.getAudience() == null || claims.getAudience().stream().noneMatch(clientIds::contains)
                || claims.getSubject() == null) {
            throw new BusinessException(ErrorCode.SOCIAL_TOKEN_INVALID);
        }
        Object verified = claims.get("email_verified");
        return new SocialIdentity(SocialProvider.GOOGLE, claims.getSubject(), claims.get("email", String.class),
                Boolean.TRUE.equals(verified) || "true".equals(verified));
    }

    private Key keyFor(String kid) {
        if (kid == null) {
            throw new BusinessException(ErrorCode.SOCIAL_TOKEN_INVALID);
        }
        Key key = keys.get(kid);
        if (key == null) {
            key = refetch().get(kid);
        }
        if (key == null) {
            throw new BusinessException(ErrorCode.SOCIAL_TOKEN_INVALID);
        }
        return key;
    }

    private synchronized Map<String, Key> refetch() {
        Instant now = clock.instant();
        if (!keys.isEmpty() && Duration.between(fetchedAt, now).compareTo(MIN_REFETCH) < 0) {
            return keys;
        }
        try {
            String body = restClient.get().uri(properties.getGoogle().getJwksUrl()).retrieve().body(String.class);
            Map<String, Key> fresh = new HashMap<>();
            for (Jwk<?> jwk : Jwks.setParser().build().parse(body).getKeys()) {
                fresh.put(jwk.getId(), jwk.toKey());
            }
            keys = Map.copyOf(fresh);
            fetchedAt = now;
            return keys;
        } catch (RestClientException | JwtException | IllegalArgumentException e) {
            log.warn("구글 공개키를 받지 못했다: {}", e.toString());
            throw new BusinessException(ErrorCode.SOCIAL_LOGIN_UNAVAILABLE);
        }
    }
}
