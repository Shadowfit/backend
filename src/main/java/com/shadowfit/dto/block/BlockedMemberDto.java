package com.shadowfit.dto.block;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.shadowfit.model.member.MemberBlock;

import java.time.LocalDateTime;

/** 내가 차단한 사람 한 명 — 마이페이지 «차단한 사용자» 목록. */
public record BlockedMemberDto(
        Long memberId,
        String username,
        String profileImageUrl,
        @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd'T'HH:mm:ss")
        LocalDateTime blockedAt
) {
    public static BlockedMemberDto from(MemberBlock block) {
        return new BlockedMemberDto(
                block.getBlocked().getId(),
                block.getBlocked().getUsername(),
                block.getBlocked().getProfileImageUrl(),
                block.getCreatedAt());
    }
}
