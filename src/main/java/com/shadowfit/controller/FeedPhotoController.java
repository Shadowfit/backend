package com.shadowfit.controller;

import com.shadowfit.service.group.FeedPhotoStorage;
import com.shadowfit.service.group.FeedPhotoUrlSigner;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;


/**
 * 피드 공유 사진 내려주기 — 로그인 대신 주소의 서명으로 연다(security.whitelist). 웹의 {@code <img>} 는 Authorization
 * 헤더를 못 싣는다. 서명 주소는 모임 피드·관리자 응답에만 실리고 하루 안에 만료된다({@link FeedPhotoUrlSigner}). 캐시도 그 주소가
 * 만료될 때까지만 둔다(Claude 선택, 사용자 미확정 2026-12-27) — 주소가 바뀌면 다시 안 쓰이고, 지운 사진만 기기에 남는다.
 *
 * <p>🔴 캐시는 <b>{@code private}</b> — 받은 기기만 캐시하고, 중간의 공유 캐시(프록시·CDN)는 담지 않는다. 예전에는
 * {@code max-age} 만 붙어 공유 캐시가 담을 수 있었고, 그러면 탈퇴·글 삭제로 파일을 지워도 그 사본이 최대 30일 남는다.
 * ({@code X-Content-Type-Options: nosniff} 는 Spring Security 기본 헤더가 이미 붙인다.)
 * 저장된 파일에는 촬영 위치 같은 메타데이터가 없다 — 저장할 때 걷어낸다({@code ImageMetadataStripper}).
 */
@Tag(name = "그룹", description = "모임 피드·리액션")
@RestController
@RequiredArgsConstructor
public class FeedPhotoController {

    private final FeedPhotoStorage feedPhotoStorage;
    private final FeedPhotoUrlSigner urlSigner;

    @Operation(summary = "피드 사진", description = "공유 글 payload 의 photoUrl 을 그대로 쓴다. 서명이 없거나 틀리거나 만료되면 403, 없는 사진이면 404.")
    @GetMapping("/feed-photos/{name}")
    public ResponseEntity<Resource> photo(@PathVariable String name,
                                          @RequestParam(defaultValue = "0") long exp,
                                          @RequestParam(required = false) String sig) {
        if (!urlSigner.isValid(name, exp, sig)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        return feedPhotoStorage.load(name)
                .map(photo -> ResponseEntity.ok()
                        .contentType(MediaType.parseMediaType(FeedPhotoStorage.contentType(name)))
                        .cacheControl(CacheControl.maxAge(urlSigner.remaining(exp)).cachePrivate())
                        .body(photo))
                .orElse(ResponseEntity.notFound().build());
    }
}
