package com.shadowfit.dto.notice;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.shadowfit.model.notice.Notice;

import java.time.LocalDateTime;

/** 회원이 보는 공지 한 건. */
public record NoticeDto(
        Long id,
        String title,
        String content,
        boolean pinned,
        @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd'T'HH:mm:ss") LocalDateTime publishedAt
) {
    public static NoticeDto from(Notice n) {
        return new NoticeDto(n.getId(), n.getTitle(), n.getContent(), n.isPinned(), n.getPublishedAt());
    }
}
