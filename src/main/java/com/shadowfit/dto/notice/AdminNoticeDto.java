package com.shadowfit.dto.notice;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.shadowfit.model.notice.Notice;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/** 관리자 공지 목록의 한 줄. */
public record AdminNoticeDto(
        Long id,
        String title,
        String content,
        boolean pinned,
        @Schema(nullable = true, description = "null 이면 초안이거나 내린 글") @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd'T'HH:mm:ss") LocalDateTime publishedAt,
        @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd'T'HH:mm:ss") LocalDateTime updatedAt,
        @Schema(description = "마지막으로 고친 관리자") String updatedBy
) {
    public static AdminNoticeDto from(Notice n) {
        return new AdminNoticeDto(n.getId(), n.getTitle(), n.getContent(), n.isPinned(), n.getPublishedAt(), n.getUpdatedAt(), n.getUpdatedBy());
    }
}
