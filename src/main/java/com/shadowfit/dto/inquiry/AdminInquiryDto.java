package com.shadowfit.dto.inquiry;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.shadowfit.model.inquiry.Inquiry;
import com.shadowfit.model.inquiry.InquiryCategory;
import com.shadowfit.model.inquiry.InquiryCause;
import com.shadowfit.model.inquiry.InquiryDiagnostics;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/** 관리자 문의 목록의 한 줄. */
public record AdminInquiryDto(
        Long id,
        Long memberId,
        String username,
        String email,
        InquiryCategory category,
        String content,
        @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd'T'HH:mm:ss") LocalDateTime createdAt,
        @Schema(nullable = true) String answer,
        @Schema(nullable = true) @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd'T'HH:mm:ss") LocalDateTime answeredAt,
        @Schema(nullable = true, description = "답한 관리자") String answeredBy,
        @Schema(description = "회원이 답변을 읽었다") boolean answerRead,
        @Schema(nullable = true, description = "관리자가 고른 원인. null = 아직 안 고름") InquiryCause cause,
        @Schema(nullable = true, description = "이어진 GitHub 이슈 번호") Integer issueNumber,
        @Schema(description = "원인까지 해결됐다") boolean resolved,
        @Schema(nullable = true, description = "회원이 함께 보낸 기기 정보") InquiryDiagnostics diagnostics
) {
    public static AdminInquiryDto from(Inquiry i) {
        return new AdminInquiryDto(i.getId(), i.getMember().getId(), i.getMember().getUsername(), i.getMember().getEmail(),
                i.getCategory(), i.getContent(), i.getCreatedAt(), i.getAnswer(), i.getAnsweredAt(), i.getAnsweredBy(),
                i.getAnswerReadAt() != null, i.getCause(), i.getIssueNumber(), i.getResolvedAt() != null, i.getDiagnostics());
    }
}
