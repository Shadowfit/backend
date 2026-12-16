package com.shadowfit.dto.admin;

import jakarta.validation.constraints.NotBlank;

/**
 * 관리자 회원 삭제 본문 — 지울 회원의 이메일을 다시 적는다(AdminMemberService.deleteMember).
 * 주소 쿼리가 아니라 본문에 싣는 이유: 이메일이 접근 로그·프록시 로그에 남지 않게.
 */
public record AdminMemberDeleteRequestDto(@NotBlank String confirmEmail) {
}
