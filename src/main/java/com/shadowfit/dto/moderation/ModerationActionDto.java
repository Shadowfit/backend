package com.shadowfit.dto.moderation;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.shadowfit.model.moderation.ModerationAction;
import com.shadowfit.model.moderation.ModerationActionType;
import com.shadowfit.model.moderation.ReportTargetType;

import java.time.LocalDateTime;

/** 관리자 조치 감사 로그 한 줄. */
public record ModerationActionDto(
        Long id,
        String adminEmail,
        ModerationActionType action,
        ReportTargetType targetType,
        Long targetId,
        String reason,
        @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd'T'HH:mm:ss") LocalDateTime createdAt
) {
    public static ModerationActionDto from(ModerationAction a) {
        return new ModerationActionDto(a.getId(), a.getAdminEmail(), a.getAction(), a.getTargetType(),
                a.getTargetId(), a.getReason(), a.getCreatedAt());
    }
}
