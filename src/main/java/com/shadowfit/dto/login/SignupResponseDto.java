package com.shadowfit.dto.login;

/**
 * 회원가입 응답.
 *
 * <p>예전엔 username 을 <b>문자열 그대로</b>(text/plain 또는 Accept 에 따라 text/html) 돌려줬다. 사용자가 넣은 값을
 * 그대로 되돌리는 응답이라 CodeQL 이 반사형 XSS(java/xss)로 잡았다(보안 점검 2026-12-04). JSON 으로 감싸면
 * 브라우저가 HTML 로 해석할 여지가 없다. 앱·관리자 웹 어디도 이 응답 본문을 읽지 않는다.
 */
public record SignupResponseDto(String username) {
}
