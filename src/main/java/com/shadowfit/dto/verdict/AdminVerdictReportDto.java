package com.shadowfit.dto.verdict;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.shadowfit.model.verdict.VerdictReason;
import com.shadowfit.model.verdict.VerdictReport;
import com.shadowfit.model.verdict.VerdictTruth;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.List;

/** 관리자 판정 신고 목록의 한 줄. 누가 보냈는지는 판단에 쓰지 않으므로 싣지 않는다. */
public record AdminVerdictReportDto(
        Long id,
        Long sessionId,
        String exerciseName,
        boolean counted,
        int repNo,
        VerdictReason reason,
        @Schema(description = "AI 가 좋은 자세로 보았다(정석 기준 이상이고 교정 알림 없음)") boolean aiGood,
        double aiSyncRate,
        @Schema(nullable = true, description = "가장 깊이 앉았을 때의 무릎각(도)") Double aiKneeAngle,
        @Schema(description = "그 회차의 교정 알림 종류(FeedbackType)") List<String> aiFeedback,
        @Schema(nullable = true, description = "세지 않은 이유(RejectedAttemptReason)") String aiRejectReason,
        @Schema(nullable = true, description = "판정한 규칙(코드 버전-정석 기준-주의 기준). 모르면 null", example = "r1-80-60") String judgementRule,
        @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd'T'HH:mm:ss") LocalDateTime createdAt,
        @Schema(nullable = true) VerdictTruth truth,
        @Schema(nullable = true) @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd'T'HH:mm:ss") LocalDateTime reviewedAt,
        @Schema(nullable = true, description = "확인한 관리자") String reviewedBy
) {
    public static AdminVerdictReportDto from(VerdictReport v) {
        return new AdminVerdictReportDto(v.getId(), v.getSession().getId(), v.getSession().getExercise().getName(),
                v.isRepCounted(), v.getRepNo(), v.getReason(), v.isAiGood(), v.getAiSyncRate(), v.getAiKneeAngle(),
                v.getAiFeedback() == null ? List.of() : List.of(v.getAiFeedback().split(",")),
                v.getAiRejectReason(), v.getSession().getJudgementRule(), v.getCreatedAt(), v.getTruth(), v.getReviewedAt(), v.getReviewedBy());
    }
}
