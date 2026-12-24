package com.shadowfit.dto.inquiry;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.shadowfit.model.inquiry.Inquiry;
import com.shadowfit.model.inquiry.InquiryCategory;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/** 내 문의 한 건. 답한 관리자가 누구인지는 싣지 않는다. */
public record InquiryDto(
        Long id,
        InquiryCategory category,
        String content,
        @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd'T'HH:mm:ss") LocalDateTime createdAt,
        @Schema(nullable = true, description = "답변. 없으면 null(답변 대기)") String answer,
        @Schema(nullable = true) @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd'T'HH:mm:ss") LocalDateTime answeredAt,
        @Schema(description = "아직 안 읽은 답변이 있다") boolean unread
) {
    public static InquiryDto from(Inquiry i) {
        return new InquiryDto(i.getId(), i.getCategory(), i.getContent(), i.getCreatedAt(), i.getAnswer(), i.getAnsweredAt(),
                i.getAnsweredAt() != null && i.getAnswerReadAt() == null);
    }
}
