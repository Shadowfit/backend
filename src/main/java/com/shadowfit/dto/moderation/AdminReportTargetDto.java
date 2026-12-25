package com.shadowfit.dto.moderation;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.shadowfit.model.moderation.ModerationStatus;
import com.shadowfit.model.moderation.ReportReason;
import com.shadowfit.model.moderation.ReportTargetType;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** 관리자 신고 목록의 한 줄 = 신고된 대상 하나(신고들을 대상 단위로 묶었다). */
public record AdminReportTargetDto(
        ReportTargetType targetType,
        Long targetId,
        @Schema(description = "대상이 이미 지워졌으면 false(모임 삭제·탈퇴 등) — 미리보기가 비어 있다") boolean targetExists,
        Long ownerId,
        String ownerUsername,
        @Schema(nullable = true, description = "정지가 풀리는 시각 — null 이거나 지났으면 정지 아님, 9999-12-31 이면 영구") @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd'T'HH:mm:ss") LocalDateTime ownerSuspendedUntil,
        @Schema(description = "글·응원이 속한 모임(MEMBER 면 null)") Long groupId,
        String groupName,
        @Schema(description = "FEED_POST: 캡션, CHEER: 응원 문구, MEMBER: 닉네임") String text,
        @Schema(description = "CHEER: 신고 당시 문구(서로 다른 것만, 오래된 신고부터) — 작성자가 지우거나 고쳐도 남는다. 다른 대상은 빈 목록") List<String> reportedTexts,
        @Schema(description = "FEED_POST 의 사진 \"/feed-photos/…\" 또는 MEMBER 의 프로필 사진(없으면 null)") String imageUrl,
        @Schema(description = "글·응원의 현재 검수 상태 — null 정상, HIDDEN 자동 숨김, REMOVED 삭제") ModerationStatus moderationStatus,
        long reportCount,
        Map<ReportReason, Long> reasons,
        @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd'T'HH:mm:ss") LocalDateTime firstReportedAt,
        @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd'T'HH:mm:ss") LocalDateTime lastReportedAt
) {
}
