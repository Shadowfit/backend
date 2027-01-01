package com.shadowfit.global.security.jwt;

import com.shadowfit.dto.login.CustomUserInfoDto;
import io.jsonwebtoken.*;
import io.jsonwebtoken.security.SecurityException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.time.ZonedDateTime;
import java.util.Date;
import java.time.Clock;

@Slf4j
@Component
public class JwtUtil {

    /** 토큰 종류 claim. access 와 refresh 는 서명 키가 같아서, 이 claim 이 없으면 서로 바꿔 쓸 수 있다. */
    static final String CLAIM_TYPE = "typ";
    static final String TYPE_ACCESS = "access";
    static final String TYPE_REFRESH = "refresh";

    private final JwtKeys keys;
    private final long accessTokenExpTime;
    private final long refreshTokenExpTime;
    private final Clock clock; // 발급·만료 시각의 기준 — ClockConfig 빈(#640)

    public JwtUtil(
            final JwtKeys keys,
            @Value("${jwt.expiration_time}") final long accessTokenExpTime,
            @Value("${jwt.refresh_expiration_time}") final long refreshTokenExpTime,
            final Clock clock)
    {
        this.keys = keys;
        this.accessTokenExpTime = accessTokenExpTime;
        this.refreshTokenExpTime = refreshTokenExpTime;
        this.clock = clock;
    }

    // Access Token 생성
    public String createAccessToken(CustomUserInfoDto member){
        return createToken(member, accessTokenExpTime);
    }

    /**
     * refresh token 생성. {@code tokenVersion} 을 {@code ver} claim 으로 실어 보낸다 (이슈 #135).
     *
     * <p>⚠️ <b>탐지용이 아니다.</b> 폐기 판정은 {@code refresh_token.token} 과의 일치 하나로 끝난다 —
     * 서명이 유효한데 저장된 토큰과 다르면 그건 정의상 우리가 발급했던 구본이다. 이 claim 의 용도는
     * <b>직전 세대인지 가리는 것</b>이고, 그건 «응답을 못 받은 클라의 재시도» 를 «탈취» 와 구분하는
     * 유예 판정에만 쓰인다 ({@code decisions/token-lifecycle.md} §4-1).
     *
     * <p>claim 이 <b>서명 안에</b> 들어간다는 점이 핵심이다. 클라이언트가 ver 을 조작해 유예를
     * 얻어내려면 서명을 위조해야 한다.
     */
    public String createRefreshToken(CustomUserInfoDto member, long tokenVersion) {
        return createToken(member, refreshTokenExpTime, tokenVersion);
    }

    /**
     * refresh JWT 의 {@code ver} claim. <b>claim 이 없으면 0</b> 을 돌려준다.
     *
     * <p>0 이 기본값인 것은 마이그레이션 호환 때문이다. V3 이전에 발급된 refresh token 에는 이
     * claim 이 아예 없고, 같은 마이그레이션이 기존 행의 {@code token_version} 을 0 으로 채운다
     * ({@code V3__add_refresh_token_version.sql}). 그래서 0 == 0 으로 통과해 <b>배포가 기존 로그인
     * 세션을 끊지 않는다.</b> 여기서 -1 이나 예외를 돌려주면 배포 순간 전 사용자가 재로그인한다.
     */
    public long getTokenVersion(String token) {
        Object ver = parseClaims(token).get("ver");
        if (ver == null) {
            return 0L;
        }
        return ((Number) ver).longValue();
    }

    // 빌더 패턴으로 데이터를 직접 주입하여 누락 방지
    private String createToken(CustomUserInfoDto member, long expireTime){
        return createToken(member, expireTime, null);
    }

    private String createToken(CustomUserInfoDto member, long expireTime, Long tokenVersion){
        ZonedDateTime now = ZonedDateTime.now(clock);
        ZonedDateTime tokenValidity = now.plusSeconds(expireTime);

        JwtBuilder builder = Jwts.builder()
                .setSubject(member.getEmail()) // 필터에서 getSubject로 꺼낼 값
                .claim("userId", member.getEmail())
                .claim("role", member.getRole())
                // 종류를 서명 안에 싣는다. refresh(7일)가 access 자리에서 통하면 로그아웃·만료 설계가 무의미해진다.
                .claim(CLAIM_TYPE, tokenVersion != null ? TYPE_REFRESH : TYPE_ACCESS);

        // access token 에는 안 붙는다 — 회전 대상이 아니라서 비교할 상대가 없다.
        if (tokenVersion != null) {
            builder = builder.claim("ver", tokenVersion);
        }

        return builder
                .setIssuedAt(Date.from(now.toInstant()))
                .setExpiration(Date.from(tokenValidity.toInstant()))
                .signWith(keys.signing(), SignatureAlgorithm.HS256)
                .compact();
    }

    /**
     * refresh 토큰인가. {@code typ=refresh} 이거나, {@code typ} 가 생기기 전에 발급된 토큰 중 {@code ver}
     * claim 을 가진 것(refresh 만 {@code ver} 를 갖는다 — {@link #createToken})이면 true.
     *
     * <p>{@code typ} 도 {@code ver} 도 없는 토큰은 access 로 본다 — 이 변경이 배포되기 전에 발급된
     * access 토큰(최대 30분)이 배포 순간 거부되어 전원이 로그아웃되는 것을 막는 전환 규칙이다.
     * 서명이 유효하지 않으면 호출자가 먼저 {@link #isValidToken} 으로 걸러야 하고, 여기서는 false.
     */
    public boolean isRefreshToken(String token) {
        try {
            Claims claims = parseClaims(token);
            return TYPE_REFRESH.equals(claims.get(CLAIM_TYPE)) || claims.containsKey("ver");
        } catch (JwtException | IllegalArgumentException e) {
            return false;
        }
    }

    /** 이 토큰이 {@code at} 전에 발급됐나 — 비밀번호를 바꾸기 전의 토큰을 거른다. iat 은 초 단위라 같은 초에 발급된 것은 통과한다. */
    public boolean isIssuedBefore(String token, java.time.LocalDateTime at) {
        return at != null && parseClaims(token).getIssuedAt().toInstant().isBefore(at.atZone(clock.getZone()).toInstant());
    }

    /** 토큰 발급 시각 — 연결을 오래 쥐는 쪽(그룹 WebSocket)이 나중에 비밀번호 변경과 견주려고 남겨 둔다. */
    public java.time.Instant getIssuedAt(String token) {
        return parseClaims(token).getIssuedAt().toInstant();
    }

    // 문자열 userId를 반환하도록 추출 로직 변경
    public String getUserEmail(String token){
        return parseClaims(token).getSubject();
    }

    // JWT 검증
    // ⚠️ 2026-07-24 수정: 위에서 io.jsonwebtoken.security.SecurityException을 명시 import하지
    // 않았을 땐 여기 SecurityException이 java.lang.SecurityException으로 잘못 resolve돼(io.jsonwebtoken
    // 패키지엔 이 이름의 클래스가 base package에 없음), 서명 변조 토큰(io.jsonwebtoken.security.
    // SignatureException)이 이 catch에 안 걸리고 그대로 던져지는 버그가 있었음 — JwtUtilTest로 발견.
    public boolean isValidToken(String token){
        try{
            parseVerified(token);
            return true;
        } catch (SecurityException | MalformedJwtException e) {
            log.info("Invalid JWT signature.", e);
        } catch (ExpiredJwtException e) {
            log.info("Expired JWT token.", e);
        } catch (UnsupportedJwtException e) {
            log.info("Unsupported JWT token.", e);
        } catch (IllegalArgumentException e) {
            log.info("JWT claims string is empty.", e);
        }
        return false;
    }

    // getExpiration(token) 이 여기 있었다 — 토큰의 exp 를 epoch millis 로 꺼내는 두 줄이었고,
    // 유일한 용도가 «블랙리스트에 넣을 때 언제까지 막을지» 를 같이 저장하는 것이었다.
    // 블랙리스트를 없애면서(이슈 #137, decisions/token-lifecycle.md ㄴ-4) 호출부가 0 이 됐다.
    // 만료 시각이 다시 필요해지면 parseClaims(token).getExpiration() 으로 바로 얻을 수 있다.

    // 만료 검증도 발급과 같은 시계로 — 시험이 고정 시계로 발급한 토큰을 시스템 시계로 검증하면 어긋난다(#640).
    private java.util.Date jwtNow() {
        return java.util.Date.from(clock.instant());
    }

    /** 서명이 안 맞을 때만 다음 키로 넘어간다. 만료·형식 오류는 어느 키로 봐도 같아 바로 던진다. */
    private Claims parseVerified(String token) {
        SecurityException mismatch = null;
        for (SecretKey key : keys.accepted()) {
            try {
                return Jwts.parser().verifyWith(key).clock(this::jwtNow).build()
                        .parseSignedClaims(token)
                        .getPayload();
            } catch (SecurityException e) {
                mismatch = e;
            }
        }
        throw mismatch;
    }

    // Claims 추출
    public Claims parseClaims(String accessToken){
        try{
            return parseVerified(accessToken);
        } catch(ExpiredJwtException e){
            return e.getClaims();
        }
    }
}